package com.innbucks.bookingservice.client;

import org.springframework.beans.factory.annotation.Autowired;
import com.innbucks.bookingservice.config.OutboundMessageMetrics;
import com.innbucks.common.ticket.TicketNumbers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.common.email.BrandedEmailRenderer;
import com.innbucks.common.email.EmailSignature;
import com.innbucks.bookingservice.config.InnbucksNotifyProperties;
import com.innbucks.bookingservice.util.SmsTextSanitizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Sends plain-text email AND SMS through the InnBucks public notification API:
 * {@code POST /api/notification/email} and {@code POST /api/notification/sms} on
 * the same API Gateway the payment rail uses. Auth mirrors
 * {@code payment-service}'s {@code InnbucksApiClient}: an
 * {@code X-Api-Key} header plus a bearer token obtained from
 * {@code POST /auth/third-party} (cached until its JWT {@code exp}, refreshed
 * once on a 401).
 *
 * <p>Wire body: {@code {subject, message, reference, destinationEmail}} — plain
 * text only (the API has no HTML flag), so email copy matches the SMS/WhatsApp
 * standard. The endpoint validates {@code reference} (max ~46 chars) and
 * charset-validates {@code subject} (ASCII only — an em-dash draws 400
 * "Invalid subject"); both are normalised here so callers can't trip them.
 * The message body accepts Unicode and is passed through untouched. Used by {@code BookingConfirmedNotificationListener} for the
 * confirmed-ticket email; the scannable QR is delivered over WhatsApp, not here.
 * Any rejection / connectivity failure surfaces as
 * {@link NotificationDeliveryException} so callers keep best-effort semantics.
 * Never logs the subject or message body.
 */
@Slf4j
@Component
public class EmailNotificationClient {

    /** Counts what is sent (TIC-185); absent in hand-built unit tests. */
    private OutboundMessageMetrics messageMetrics;

    @Autowired(required = false)
    public void setMessageMetrics(OutboundMessageMetrics messageMetrics) {
        this.messageMetrics = messageMetrics;
    }

    private static final String LOGIN_PATH = "/auth/third-party";
    private static final String EMAIL_PATH = "/api/notification/email";
    private static final String SMS_PATH = "/api/notification/sms";
    private static final String API_KEY_HEADER = "X-Api-Key";
    /** Longest reference observed to pass the notification API's validation. */
    private static final int MAX_REFERENCE_LENGTH = 46;

    private final RestClient restClient;
    private final InnbucksNotifyProperties properties;
    private final ObjectMapper objectMapper;
    /**
     * Own-SMTP delivery (SES). When enabled it replaces the notification
     * API for EMAIL only — SMS keeps riding the API either way.
     */
    private final SmtpEmailSender smtpEmailSender;

    /**
     * The notification API bearer token. Single-flight, never {@code synchronized}:
     * a slow login must not block senders that hold a usable token (CLAUDE.md,
     * "Upstream token caches are single-flight, never synchronized").
     */
    private final SingleFlightTokenCache<String> tokens;

    @org.springframework.beans.factory.annotation.Autowired
    public EmailNotificationClient(@Qualifier("innbucksNotifyRestClient") RestClient restClient,
                                   InnbucksNotifyProperties properties,
                                   ObjectMapper objectMapper,
                                   SmtpEmailSender smtpEmailSender) {
        this.restClient = restClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.smtpEmailSender = smtpEmailSender;
        this.tokens = new SingleFlightTokenCache<>("Notification API", this::login,
                SingleFlightTokenCache.waitBound(properties.getConnectTimeoutMs(), properties.getReadTimeoutMs()),
                NotificationDeliveryException::new, Clock.systemUTC());
    }

    /**
     * Notification-API-only constructor: no SMTP sender, so
     * {@link #sendEmail} always takes the API path. Used by the contract
     * tests, which pin that wire format.
     */
    public EmailNotificationClient(@Qualifier("innbucksNotifyRestClient") RestClient restClient,
                                   InnbucksNotifyProperties properties,
                                   ObjectMapper objectMapper) {
        this(restClient, properties, objectMapper, null);
    }

    /**
     * Send a plain-text email to a single recipient.
     *
     * @throws NotificationDeliveryException on blank input, missing config, an
     *         upstream rejection, or a connectivity failure.
     */
    public void sendEmail(String to, String subject, String message, String reference) {
        OutboundMessageMetrics.around(messageMetrics, OutboundMessageMetrics.EMAIL,
                () -> sendEmailNow(to, subject, message, reference));
    }

    private void sendEmailNow(String to, String subject, String message, String reference) {
        if (to == null || to.isBlank()) {
            throw new NotificationDeliveryException("Email recipient is blank");
        }
        if (subject == null || subject.isBlank()) {
            throw new NotificationDeliveryException("Email subject is blank");
        }
        if (message == null || message.isBlank()) {
            throw new NotificationDeliveryException("Email message is blank");
        }
        // Branded HTML (default — the gateway renders the message field as HTML)
        // or, as a rollback, plain text closed with the standard footer. Built
        // here so both delivery paths below send the identical body.
        String body = properties.isHtmlEnabled()
                ? BrandedEmailRenderer.render(subject, message, properties.getLogoUrl())
                : EmailSignature.appendTo(message);

        // Own-SMTP first when this cell is configured for it (app.mail.enabled).
        // It is the only path where WE compose the From header, so it is the
        // only way the message can present its own display name (e.g.
        // "Ticketize") instead of whatever the shared notification API stamps
        // on every product's mail. The API stays as the fallback below, so a
        // broken SES config degrades to the previous behaviour rather than
        // silently dropping the message.
        if (smtpEmailSender != null && smtpEmailSender.isEnabled()) {
            try {
                smtpEmailSender.send(to, subject, body, properties.isHtmlEnabled());
                log.info("Email delivered via SMTP");
                return;
            } catch (RuntimeException e) {
                log.warn("SMTP email delivery failed, falling back to the notification API: {}",
                        e.getMessage());
            }
        }
        requireConfigured();
        String candidate = (reference != null && !reference.isBlank())
                ? reference
                : "TKT-EMAIL-" + UUID.randomUUID();
        // Observed live (2026-07-23): the email endpoint 400s
        // {"errors":["Invalid reference"]} for references longer than ~46 chars
        // (46 = the TKT-EMAIL-<uuid> auto-gen passes; 52 is rejected). Clamp
        // defensively so a long caller-supplied ref degrades to a truncated
        // trace id instead of killing the whole send. Final so the auth-retry
        // lambda can capture it.
        final String ref;
        if (candidate.length() > MAX_REFERENCE_LENGTH) {
            ref = candidate.substring(0, MAX_REFERENCE_LENGTH);
            log.warn("Email reference '{}' exceeds {} chars — clamped to '{}'",
                    candidate, MAX_REFERENCE_LENGTH, ref);
        } else {
            ref = candidate;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        // Observed live (2026-07-23): the email endpoint ALSO charset-validates
        // the SUBJECT — an em-dash draws 400 {"errors":["Invalid subject"]}
        // while the identical ASCII text is accepted. The message body was NOT
        // flagged on the same sends, so only the subject is transliterated;
        // the body keeps its typography.
        payload.put("subject", SmsTextSanitizer.toGsmSafe(subject));
        payload.put("message", body);
        payload.put("reference", ref);
        payload.put("destinationEmail", to);

        withAuthRetryOn401(token -> {
            try {
                restClient.post()
                        .uri(EMAIL_PATH)
                        .header(API_KEY_HEADER, properties.getApiKey())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .toBodilessEntity();
                return null;
            } catch (RestClientResponseException ex) {
                if (ex.getStatusCode().value() == 401) {
                    throw new UnauthorizedException();
                }
                log.warn("Notification API rejected email ref={} status={} body={}",
                        ref, ex.getStatusCode(), TicketNumbers.redactIn(ex.getResponseBodyAsString()));
                throw new NotificationDeliveryException(
                        "Notification API rejected email: HTTP " + ex.getStatusCode().value(), ex);
            } catch (NotificationDeliveryException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                log.warn("Notification API unreachable for email ref={} error={}", ref, ex.getMessage());
                throw new NotificationDeliveryException(
                        "Notification API unreachable: " + ex.getMessage(), ex);
            }
        });
        log.info("Email notification accepted by notification API ref={}", ref);
    }

    /**
     * Send a plain-text SMS to a single MSISDN through the same authenticated
     * notification API as {@link #sendEmail} ({@code POST /api/notification/sms},
     * body {@code {message, reference, destinationMsisdn}}). Never logs the
     * message body or the MSISDN.
     *
     * @throws NotificationDeliveryException on blank input, missing config, an
     *         upstream rejection, or a connectivity failure.
     */
    public void sendSms(String to, String message, String reference) {
        OutboundMessageMetrics.around(messageMetrics, OutboundMessageMetrics.SMS,
                () -> sendSmsNow(to, message, reference));
    }

    private void sendSmsNow(String to, String message, String reference) {
        if (to == null || to.isBlank()) {
            throw new NotificationDeliveryException("SMS recipient is blank");
        }
        if (message == null || message.isBlank()) {
            throw new NotificationDeliveryException("SMS message is blank");
        }
        requireConfigured();
        String ref = (reference != null && !reference.isBlank())
                ? reference
                : "TKT-SMS-" + UUID.randomUUID();

        Map<String, Object> payload = new LinkedHashMap<>();
        // GSM-7 safety: the SMS gateway rejects non-GSM/non-ASCII chars (e.g. the
        // em-dash in a "— The InnBucks Team" sign-off) with 400 "Invalid message".
        // Transliterate to ASCII on the SMS path only (email keeps its typography).
        payload.put("message", SmsTextSanitizer.toGsmSafe(message));
        payload.put("reference", ref);
        payload.put("destinationMsisdn", to);

        withAuthRetryOn401(token -> {
            try {
                restClient.post()
                        .uri(SMS_PATH)
                        .header(API_KEY_HEADER, properties.getApiKey())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .toBodilessEntity();
                return null;
            } catch (RestClientResponseException ex) {
                if (ex.getStatusCode().value() == 401) {
                    throw new UnauthorizedException();
                }
                log.warn("Notification API rejected SMS ref={} status={} body={}",
                        ref, ex.getStatusCode(), TicketNumbers.redactIn(ex.getResponseBodyAsString()));
                throw new NotificationDeliveryException(
                        "Notification API rejected SMS: HTTP " + ex.getStatusCode().value(), ex);
            } catch (NotificationDeliveryException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                log.warn("Notification API unreachable for SMS ref={} error={}", ref, ex.getMessage());
                throw new NotificationDeliveryException(
                        "Notification API unreachable: " + ex.getMessage(), ex);
            }
        });
        log.info("SMS notification accepted by notification API ref={}", ref);
    }

    /** Run an authed call; on 401, force one token refresh and replay once. */
    private <T> T withAuthRetryOn401(Function<String, T> call) {
        String token = tokens.get();
        try {
            return call.apply(token);
        } catch (UnauthorizedException first) {
            log.info("Notification API returned 401 — refreshing token and replaying once");
            try {
                return call.apply(tokens.refreshAfterRejection(token));
            } catch (UnauthorizedException second) {
                throw new NotificationDeliveryException(
                        "Notification API rejected our credentials twice (401) — check BANK_API_USERNAME/PASSWORD/KEY");
            }
        }
    }

    /**
     * One {@code POST /auth/third-party} login. Run only by
     * {@link SingleFlightTokenCache}, which shares it between concurrent callers.
     * Refreshes 30s before the token's {@code exp}; a caller that arrives in
     * those 30s while another refreshes keeps using the current token.
     */
    private SingleFlightTokenCache.CachedToken<String> login() {
        try {
            String raw = restClient.post()
                    .uri(LOGIN_PATH)
                    .header(API_KEY_HEADER, properties.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("username", properties.getUsername(),
                            "password", properties.getPassword()))
                    .retrieve()
                    .body(String.class);
            Map<String, Object> parsed = parseJson(raw);
            Object token = parsed.get("accessToken");
            if (token == null || token.toString().isBlank()) {
                throw new NotificationDeliveryException("Notification API login returned no accessToken");
            }
            String accessToken = token.toString();
            Instant expiresAt = deriveExpiry(accessToken);
            Instant refreshAt = expiresAt.minusSeconds(30);
            log.info("Notification API login succeeded; token cached until {}", refreshAt);
            return new SingleFlightTokenCache.CachedToken<>(accessToken, refreshAt, expiresAt);
        } catch (RestClientResponseException e) {
            throw new NotificationDeliveryException(
                    "Notification API login failed: HTTP " + e.getStatusCode().value(), e);
        } catch (NotificationDeliveryException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new NotificationDeliveryException(
                    "Unable to reach the notification API for login: " + e.getMessage(), e);
        }
    }

    /** Best-effort JWT exp parse; falls back to the configured token TTL. */
    private Instant deriveExpiry(String jwt) {
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length >= 2) {
                String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
                Object exp = parseJson(payloadJson).get("exp");
                if (exp instanceof Number n) {
                    return Instant.ofEpochSecond(n.longValue());
                }
            }
        } catch (RuntimeException ignored) {
            // Opaque token — fall through to TTL.
        }
        return Instant.now().plus(properties.getTokenTtl());
    }

    private Map<String, Object> parseJson(String raw) {
        try {
            return objectMapper.readValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new NotificationDeliveryException("Notification API returned an unparseable response", e);
        }
    }

    private void requireConfigured() {
        if (isBlank(properties.getBaseUrl()) || isBlank(properties.getApiKey())
                || isBlank(properties.getUsername()) || isBlank(properties.getPassword())) {
            throw new NotificationDeliveryException(
                    "Notification API is not configured — set BANK_API_URL/BANK_API_KEY/BANK_API_USERNAME/BANK_API_PASSWORD");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** Internal marker for a 401 so {@link #withAuthRetryOn401} can replay once. */
    private static final class UnauthorizedException extends RuntimeException {
    }
}
