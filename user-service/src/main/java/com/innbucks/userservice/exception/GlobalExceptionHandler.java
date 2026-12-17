package com.innbucks.userservice.exception;

import com.innbucks.userservice.cells.WrongCellException;
import com.innbucks.userservice.client.NotificationDeliveryException;
import com.innbucks.userservice.dto.ApiResult;
import com.innbucks.userservice.service.AuthService;
import com.innbucks.userservice.service.RefreshTokenService;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    // A09: field-injected (required=false) so this advice is still trivially
    // constructable in a plain unit test; null there => the emits below skip.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.innbucks.userservice.config.SecurityMetrics securityMetrics;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.innbucks.userservice.service.AuditService auditService;

    // Let Spring Security's entry point / access-denied handler produce the 401/403
    // envelopes instead of being swallowed as a generic 400.
    @ExceptionHandler(AuthenticationException.class)
    public void handleAuthentication(AuthenticationException ex) throws AuthenticationException {
        throw ex;
    }

    @ExceptionHandler(AccessDeniedException.class)
    public void handleAccessDenied(AccessDeniedException ex,
                                   jakarta.servlet.http.HttpServletRequest request) throws AccessDeniedException {
        // A09: record the forbidden attempt (metric feeds AuthzDeniedSpike; audit
        // row gives forensics — "who probed what") BEFORE re-throwing, so Spring
        // Security still produces the 403 envelope. Never let audit/metric failure
        // change the 403 outcome.
        try {
            if (securityMetrics != null) securityMetrics.authzDenied(request.getMethod());
            if (auditService != null) {
                org.springframework.security.core.Authentication auth =
                        org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
                auditService.recordFailure(
                        com.innbucks.userservice.service.AuditEventType.AUTHZ_DENIED,
                        auth != null ? auth.getName() : null,
                        com.innbucks.userservice.service.AuditService.ACTOR_TYPE_USER,
                        null, null,
                        "access_denied",
                        java.util.Map.of("method", request.getMethod(), "path", request.getRequestURI()),
                        new com.innbucks.userservice.service.AuditContext(
                                com.innbucks.userservice.security.ClientAddress.forAudit(request),
                                request.getHeader("User-Agent")));
            }
        } catch (RuntimeException ignored) {
            // observability must never alter the security response
        }
        throw ex;
    }

    /**
     * @Valid bean-validation failures on @RequestBody. Surfaces field-level
     * messages in data.fields so the frontend can highlight the specific bad
     * input without parsing a free-form string. Without this handler the
     * request fell through to Spring's DefaultHandlerExceptionResolver which
     * returned a cryptic "Validation failed for object='customerTier2RegisterDTO'"
     * with no per-field detail — useless to the user.
     *
     * <p>{@code data} is a map keyed by field name, value is the
     * {@code @NotBlank(message=…)} / {@code @Size(message=…)} text from the
     * DTO. Multiple violations on the same field collapse to the first one
     * (showing all of them tends to confuse rather than help).
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (var fe : ex.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(fe.getField(),
                    fe.getDefaultMessage() == null ? "Invalid value" : fe.getDefaultMessage());
        }
        log.warn("Validation failed fields={}", fields);
        return ResponseEntity.badRequest().body(ApiResult.<Map<String, String>>builder()
                .code("400 BAD_REQUEST")
                .message("Validation failed")
                .data(fields)
                .build());
    }

    // WhatsApp / SMS notification gateway failures (OTP / approval delivery).
    // 502 so the client knows delivery failed and a rolled-back request can be
    // retried. Raw gateway text (e.g. "msisdn rejected by provider") goes to
    // logs only — the customer sees a generic retry hint.
    @ExceptionHandler(NotificationDeliveryException.class)
    public ResponseEntity<ApiResult<Void>> handleNotificationDelivery(NotificationDeliveryException ex) {
        log.warn("Notification delivery failed: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(ApiResult.error(HttpStatus.BAD_GATEWAY,
                        "We couldn't send your verification message. Please try again in a moment."));
    }

    // Domain "no such resource" surface — must come BEFORE the
    // RuntimeException fallback so a typed miss surfaces as 404 instead
    // of being demoted to 400 by the catch-all. Use NotFoundException in
    // service-layer findById().orElseThrow(...) calls.
    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ApiResult<Void>> handleNotFound(NotFoundException ex) {
        log.info("Not found: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResult.error(HttpStatus.NOT_FOUND, ex.getMessage()));
    }

    /**
     * Spring's {@link ResponseStatusException} extends RuntimeException, so
     * without this handler it would be swallowed by the {@code RuntimeException}
     * catch-all below — which downgrades status to 400 and reflects whatever
     * raw text the throw site picked. Honour the embedded status / reason
     * instead. {@code ShopStaffService} still throws ResponseStatusException
     * for 401/403/400 — those now reach the client correctly. Prefer the
     * typed {@link NotFoundException} at new throw sites.
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResult<Void>> handleResponseStatus(ResponseStatusException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        if (status == null) status = HttpStatus.INTERNAL_SERVER_ERROR;
        String reason = ex.getReason() == null ? status.getReasonPhrase() : ex.getReason();
        log.warn("ResponseStatusException status={} reason={}", status.value(), reason);
        return ResponseEntity.status(status).body(ApiResult.error(status, reason));
    }

    // Wrong-identifier / wrong-password / locked-out outcomes all surface as
    // InvalidCredentialsException. The exception's own message ("Invalid
    // credentials") is intentional, deliberately indistinguishable copy —
    // it must NOT be collapsed into the generic RuntimeException fallback
    // (which would leak nothing but also stop telling the FE WHY the login
    // failed, breaking the customer-visible auth flow). Passthrough of
    // ex.getMessage() is safe here because the message is a typed constant
    // baked into the exception, not raw upstream text.
    @ExceptionHandler(AuthService.InvalidCredentialsException.class)
    public ResponseEntity<ApiResult<Void>> handleInvalidCredentials(AuthService.InvalidCredentialsException ex) {
        log.info("Invalid credentials");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, ex.getMessage()));
    }

    // Login attempt against a registered-but-not-yet-approved account. Distinct
    // from InvalidCredentials (which is deliberately vague to avoid account
    // enumeration): "pending approval" is a state the user is entitled to know
    // about — they registered and are waiting on a SUPER_ADMIN. 403 (not 400)
    // because the credentials aren't the problem: the account is understood but
    // not yet permitted to sign in. The `account_pending_approval` error code
    // lets the FE route to a "pending approval" screen. The message is a typed
    // constant from AuthService — safe to passthrough.
    @ExceptionHandler(AuthService.AccountPendingApprovalException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handlePendingApproval(
            AuthService.AccountPendingApprovalException ex) {
        log.info("Login rejected — account pending approval");
        Map<String, String> data = new LinkedHashMap<>();
        data.put("errorCode", "account_pending_approval");
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResult.of(HttpStatus.FORBIDDEN, ex.getMessage(), data));
    }

    // Refresh-token reuse: a previously-rotated-out token was replayed, so
    // the whole family was revoked. The message ("Refresh token reuse
    // detected; family revoked") is a typed constant from RefreshTokenService
    // — safe to passthrough, and the FE needs the "reuse detected" wording
    // to route the user back to the login screen rather than silently retry.
    @ExceptionHandler(RefreshTokenService.ReuseDetectedException.class)
    public ResponseEntity<ApiResult<Void>> handleReuseDetected(RefreshTokenService.ReuseDetectedException ex) {
        log.warn("Refresh-token reuse detected: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, ex.getMessage()));
    }

    // Refresh refused because the account's current roles mandate 2FA but none
    // is enrolled — the role set was widened (or the secret admin-reset) while
    // the session was live. 403 not 400: the refresh token is genuine, the
    // account state simply isn't permitted to hold a session. The
    // `mfa_enrollment_required` code routes the FE to a full login, which lands
    // the user on forced enrolment. Message is a typed constant — safe to
    // passthrough.
    @ExceptionHandler(AuthService.MfaEnrollmentRequiredException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleMfaEnrollmentRequired(
            AuthService.MfaEnrollmentRequiredException ex) {
        log.info("Refresh rejected — MFA enrolment required for the account's current roles");
        Map<String, String> data = new LinkedHashMap<>();
        data.put("errorCode", "mfa_enrollment_required");
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResult.of(HttpStatus.FORBIDDEN, ex.getMessage(), data));
    }

    // A refresh, organization switch or MFA step for a DEACTIVATED account.
    // 401, not 400: the credential itself is genuine, but it no longer admits
    // anyone — the FE drops its stored tokens and goes to sign-in. Must sit
    // above the RuntimeException catch-all, which would demote it to a vague
    // 400 that invites a retry. Message is a typed constant — safe to passthrough.
    @ExceptionHandler(AccountInactiveException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleAccountInactive(AccountInactiveException ex) {
        log.info("Session refused — account is deactivated");
        Map<String, String> data = new LinkedHashMap<>();
        data.put("errorCode", "account_inactive");
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResult.of(HttpStatus.UNAUTHORIZED, ex.getMessage(), data));
    }

    // An access token from an ended session, presented to an /auth/** handler
    // that authenticates from its own Bearer header (JwtFilter skips /auth). 401
    // like JwtFilter's SESSION_SUPERSEDED; typed constant message — safe to pass
    // through. Above the RuntimeException catch-all, which would make it a 400.
    @ExceptionHandler(SessionSupersededException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleSessionSuperseded(SessionSupersededException ex) {
        log.info("Request refused — the presented session has been superseded");
        Map<String, String> data = new LinkedHashMap<>();
        data.put("errorCode", "session_superseded");
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResult.of(HttpStatus.UNAUTHORIZED, ex.getMessage(), data));
    }

    // Change-password validation failures. Without this handler every distinct
    // reason (wrong current password, same-as-old, expired token) collapsed into
    // the generic catch-all below ("We couldn't process your request") and the
    // user had no idea what to fix. Messages are typed constants from
    // AuthService.changePassword — safe to passthrough.
    @ExceptionHandler(AuthService.PasswordChangeException.class)
    public ResponseEntity<ApiResult<Void>> handlePasswordChange(AuthService.PasswordChangeException ex) {
        log.info("Password change rejected: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, ex.getMessage()));
    }

    // Catch-all for any RuntimeException not handled by a more specific
    // @ExceptionHandler above. Raw ex.getMessage() can carry internal text
    // (table names, stack-trace fragments, library jargon), so it goes to
    // logs only — the customer sees a generic message. Prefer adding a typed
    // exception + dedicated handler over relying on this fallback.
    /**
     * A multipart upload exceeded the configured size limit (e.g. the bulk
     * shop-staff CSV import). A client error, so 400 with a clear message —
     * not the generic 400 the RuntimeException catch-all below would give.
     */
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResult<Void>> handleMaxUpload(
            org.springframework.web.multipart.MaxUploadSizeExceededException ex) {
        log.warn("Upload rejected — exceeds max size: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST,
                        "The uploaded file is too large. Split it into smaller batches and try again."));
    }

    /**
     * An unreadable request body (malformed JSON, a wrong type). Same answer the
     * catch-all below always gave, but logged WITHOUT the exception message:
     * Jackson quotes the offending input in it ("Unrecognized token 'STI-…'"),
     * and a body can carry a secret — a staff invite token, a password — that
     * must never reach a log line.
     */
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResult<Void>> handleUnreadable(
            org.springframework.http.converter.HttpMessageNotReadableException ex) {
        // getMostSpecificCause() never returns null: the root cause, else the exception itself.
        log.warn("Unreadable request body ({})", ex.getMostSpecificCause().getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST,
                        "We couldn't process your request. Please try again."));
    }

    /**
     * A {@code @Min} / {@code @Max} on a request parameter of a {@code @Validated}
     * controller (every page {@code size}) throws {@link ConstraintViolationException}.
     * Without this handler it reached the RuntimeException catch-all below and the
     * caller read "We couldn't process your request", with no word about which
     * parameter was wrong. Name the parameter, never the Java method.
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResult<Void>> handleConstraintViolation(ConstraintViolationException ex) {
        String msg = ex.getConstraintViolations().stream()
                .map(v -> parameterName(v) + " " + v.getMessage())
                .findFirst()
                .orElse("Invalid request parameter");
        log.warn("ConstraintViolation: {}", msg);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, msg));
    }

    /** The parameter's own name, never the Java method it belongs to ("getAllEvents.size" -> "size"). */
    static String parameterName(jakarta.validation.ConstraintViolation<?> v) {
        String name = null;
        for (jakarta.validation.Path.Node node : v.getPropertyPath()) {
            name = node.getName();
        }
        return name == null || name.isBlank() ? "parameter" : name;
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ApiResult<Void>> handleRuntime(RuntimeException ex) {
        log.warn("RuntimeException ({}): {}", ex.getClass().getSimpleName(), ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST,
                        "We couldn't process your request. Please try again."));
    }

    /**
     * Wrong-cell redirect. Carries the home country and (when the registry
     * knows it) the home cell's public base URL so the FE can switch base
     * URL and retry without an extra lookup round-trip.
     */
    /**
     * Organization surface refusals (V39). The stable errorCode is what the FE
     * branches on; the message is a typed constant written for a person.
     */
    @ExceptionHandler(OrganizationException.class)
    public ResponseEntity<ApiResult<Map<String, Object>>> handleOrganization(OrganizationException ex) {
        log.info("Organization request refused status={} errorCode={}",
                ex.getStatus().value(), ex.getErrorCode());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("errorCode", ex.getErrorCode());
        data.putAll(ex.getExtra());
        return ResponseEntity.status(ex.getStatus())
                .body(ApiResult.of(ex.getStatus(), ex.getMessage(), data));
    }

    /** POS API key refusals (V51): issue, revoke and the key-for-token exchange. */
    @ExceptionHandler(PosApiKeyException.class)
    public ResponseEntity<ApiResult<Map<String, Object>>> handlePosApiKey(PosApiKeyException ex) {
        log.info("POS API key request refused status={} errorCode={}",
                ex.getStatus().value(), ex.getErrorCode());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("errorCode", ex.getErrorCode());
        if (ex.getField() != null) {
            data.put("field", ex.getField());
        }
        ResponseEntity.BodyBuilder response = ResponseEntity.status(ex.getStatus())
                .header(HttpHeaders.CACHE_CONTROL, "no-store");
        if (ex.getRetryAfterSeconds() != null) {
            data.put("retryAfterSeconds", ex.getRetryAfterSeconds());
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(ex.getRetryAfterSeconds()));
        }
        return response.body(ApiResult.of(ex.getStatus(), ex.getMessage(), data));
    }

    /** The support portal's token exchange (FC-61). Same shape as the POS key's. */
    @ExceptionHandler(SupportPortalException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleSupportPortal(SupportPortalException ex) {
        log.info("Support portal request refused status={} errorCode={}",
                ex.getStatus().value(), ex.getErrorCode());
        Map<String, String> data = new LinkedHashMap<>();
        data.put("errorCode", ex.getErrorCode());
        return ResponseEntity.status(ex.getStatus())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiResult.of(ex.getStatus(), ex.getMessage(), data));
    }

    /** Where {@link #handleStaffPolicy} answers {@code no-store}: the customer-support surface. */
    static final String SUPPORT_PATH_PREFIX = "/admin/support/";

    /**
     * Refusals of an administrative action on an account (e.g. 403
     * {@code target_not_manageable}). Same envelope as the organization
     * refusals: a stable errorCode plus any extra detail such as {@code reason}.
     *
     * <p>On {@code /admin/support/**} the answer is also {@code no-store}, like
     * every other support response: a support write whose seal fails raises
     * {@link AuditUnavailableException} (a StaffPolicyException) through here,
     * not through {@link #handleSupportPolicy}. Other paths are unchanged.
     */
    @ExceptionHandler(StaffPolicyException.class)
    public ResponseEntity<ApiResult<Map<String, Object>>> handleStaffPolicy(StaffPolicyException ex,
                                                                            jakarta.servlet.http.HttpServletRequest request) {
        log.info("Account administration refused status={} errorCode={} detail={}",
                ex.getStatus().value(), ex.getErrorCode(), ex.getExtra());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("errorCode", ex.getErrorCode());
        data.putAll(ex.getExtra());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(ex.getStatus());
        if (request.getRequestURI().startsWith(SUPPORT_PATH_PREFIX)) {
            response.header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "no-store");
        }
        if (ex.getRetryAfterSeconds() != null) {
            // A quota refusal (429): the header for clients that read it, and
            // data.retryAfterSeconds for a browser client that cannot (the
            // gateway's CORS does not expose Retry-After).
            response.header(org.springframework.http.HttpHeaders.RETRY_AFTER,
                    String.valueOf(ex.getRetryAfterSeconds()));
        }
        return response.body(ApiResult.of(ex.getStatus(), ex.getMessage(), data));
    }

    /**
     * Customer-support refusals ({@code /admin/support/**}, and the lookup
     * limiter on {@code GET /admin/device-security/**}). Same envelope as
     * {@link #handleStaffPolicy}, but the log line carries the status and
     * errorCode ONLY — never {@code extra}, never the message — because this
     * surface sits next to customer data and nothing about a customer reaches
     * a log unmasked.
     */
    @ExceptionHandler(SupportPolicyException.class)
    public ResponseEntity<ApiResult<Map<String, Object>>> handleSupportPolicy(SupportPolicyException ex) {
        log.info("Support request refused status={} errorCode={}", ex.getStatus().value(), ex.getErrorCode());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("errorCode", ex.getErrorCode());
        data.putAll(ex.getExtra());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(ex.getStatus())
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "no-store");
        if (ex.getRetryAfterSeconds() != null) {
            response.header(org.springframework.http.HttpHeaders.RETRY_AFTER,
                    String.valueOf(ex.getRetryAfterSeconds()));
        }
        return response.body(ApiResult.of(ex.getStatus(), ex.getMessage(), data));
    }

    /**
     * A sign-in or refresh for a staff account whose invite has not been
     * redeemed (V44). 401 like {@link AccountInactiveException} — the credential
     * no longer admits anyone until the person uses the invite link — with its
     * own code so the console can say where to go instead of offering a refresh.
     */
    @ExceptionHandler(StaffInvitePendingException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleStaffInvitePending(StaffInvitePendingException ex) {
        log.info("Session refused — staff account has not redeemed its invite");
        Map<String, String> data = new LinkedHashMap<>();
        data.put("errorCode", StaffInvitePendingException.ERROR_CODE);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResult.of(HttpStatus.UNAUTHORIZED, ex.getMessage(), data));
    }

    @ExceptionHandler(WrongCellException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleWrongCell(WrongCellException ex) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("errorCode", "wrong_cell");
        data.put("homeCountry", ex.getHomeCountry());
        data.put("homeBaseUrl", ex.getHomeBaseUrl());
        log.info("WrongCellException homeCountry={} homeBaseUrl={}",
                ex.getHomeCountry(), ex.getHomeBaseUrl() == null ? "<unknown>" : ex.getHomeBaseUrl());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(
                ApiResult.of(HttpStatus.CONFLICT, ex.getMessage(), data));
    }

    /** Mfa-token verify failures (wrong purpose, expired, malformed). 400 with the precise reason. */
    @ExceptionHandler(com.innbucks.userservice.security.MfaTokenService.InvalidMfaTokenException.class)
    public ResponseEntity<ApiResult<Void>> handleInvalidMfaToken(
            com.innbucks.userservice.security.MfaTokenService.InvalidMfaTokenException ex) {
        log.info("Invalid mfaToken: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, ex.getMessage()));
    }

    /** Mfa code rejected / enrolment mis-step. 400 with the user-visible reason. */
    @ExceptionHandler(com.innbucks.userservice.service.MfaService.MfaException.class)
    public ResponseEntity<ApiResult<Void>> handleMfaException(
            com.innbucks.userservice.service.MfaService.MfaException ex) {
        log.info("MFA rejected: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, ex.getMessage()));
    }
}
