package com.innbucks.eventservice.zwg;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * InnRewards' official exchange rate (loyalty-service PR #305,
 * {@code GET /loyalty/internal/exchange-rates/{currency}}, {@code X-Internal-Token}).
 *
 * <p>Wire contract, pinned by {@code LoyaltyExchangeRateClientContractTest}:
 * <ul>
 *   <li>200, a plain JSON object (no ApiResult envelope):
 *       {@code {"currency":"ZWG","ratePerUsd":26.830000,"rateId":"<uuid>",
 *       "effectiveFrom":"2026-12-01T06:00:00Z","source":"ADMIN"}}; ratePerUsd is
 *       ZWG per 1 USD → {@link Rate};</li>
 *   <li>404 {@code {"currency":"ZWG","error":"NO_FX_RATE"}} → {@link NoRate}: an
 *       answer, "no rate is in force";</li>
 *   <li>anything else (401 bodyless on a bad token, a 5xx, a 2xx that is not a
 *       JSON object with a positive rate, no connection) → {@link Unavailable}:
 *       "could not ask". Never read as "no rate".</li>
 * </ul>
 *
 * <p>event-service reads it only for the ZiG "from" price on event pages and
 * lists (TIC-181): display only, best-effort. A good answer is kept per
 * currency for {@code events.zwg.rate-cache-ttl} (30 s, at most 60 s); a "no
 * rate" or a failure is never kept. booking-service has the same client
 * (TIC-180), which prices bookings: change the two together.
 */
@Slf4j
public class LoyaltyExchangeRateClient {

    static final String PATH = "/loyalty/internal/exchange-rates/{currency}";

    /** What InnRewards answered. */
    public sealed interface Answer permits Rate, NoRate, Unavailable {
    }

    /** The official rate in force: {@code ratePerUsd} ZWG for 1 USD. */
    public record Rate(String currency, BigDecimal ratePerUsd, UUID rateId, Instant effectiveFrom, String source)
            implements Answer {
    }

    /** InnRewards answered: no rate is in force for the currency. */
    public record NoRate(String currency) implements Answer {
    }

    /** No usable answer: not a statement about the rate. */
    public record Unavailable(String reason) implements Answer {
    }

    private record Cached(Rate rate, Instant until) {
    }

    private final RestClient restClient;
    private final String internalToken;
    private final Duration cacheTtl;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public LoyaltyExchangeRateClient(RestClient restClient, String internalToken, Duration cacheTtl, Clock clock) {
        this.restClient = Objects.requireNonNull(restClient, "restClient");
        this.internalToken = internalToken == null ? "" : internalToken;
        this.cacheTtl = cacheTtl == null || cacheTtl.isNegative() ? Duration.ZERO : cacheTtl;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** The official rate for {@code currency} (e.g. ZWG). Never throws. */
    public Answer rateFor(String currency) {
        String code = currency == null ? "" : currency.trim().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z]{3}")) {
            return new Unavailable("bad_currency");
        }
        Instant now = clock.instant();
        Cached hit = cache.get(code);
        if (hit != null && now.isBefore(hit.until())) {
            return hit.rate();
        }
        Answer answer = fetch(code);
        if (answer instanceof Rate rate && !cacheTtl.isZero()) {
            cache.put(code, new Cached(rate, now.plus(cacheTtl)));
        }
        return answer;
    }

    private Answer fetch(String code) {
        if (internalToken.isBlank()) {
            log.warn("Exchange rate not read, no internal token configured currency={}", code);
            return new Unavailable("no_token");
        }
        try {
            return restClient.get()
                    .uri(PATH, code)
                    .header("X-Internal-Token", internalToken)
                    .exchange((request, response) -> read(code, response.getStatusCode(), response.getBody()));
        } catch (RuntimeException ex) {
            log.warn("Exchange rate read failed currency={} reason={}", code, ex.getClass().getSimpleName());
            return new Unavailable("io");
        }
    }

    private Answer read(String code, HttpStatusCode status, InputStream body) throws IOException {
        int value = status.value();
        if (value == 404) {
            JsonNode node = parse(body);
            if (node != null && "NO_FX_RATE".equals(text(node, "error"))) {
                log.info("No official exchange rate in force currency={}", code);
                return new NoRate(code);
            }
            log.warn("Exchange rate read answered 404 without NO_FX_RATE currency={}", code);
            return new Unavailable("404");
        }
        if (!status.is2xxSuccessful()) {
            log.warn("Exchange rate read refused currency={} status={}", code, value);
            return new Unavailable(String.valueOf(value));
        }
        JsonNode node = parse(body);
        if (node == null || !node.isObject()) {
            log.warn("Exchange rate read answered a 2xx that is not a JSON object currency={}", code);
            return new Unavailable("not_json");
        }
        BigDecimal rate = decimal(node, "ratePerUsd");
        String echoed = text(node, "currency");
        if (rate == null || rate.signum() <= 0 || (echoed != null && !code.equalsIgnoreCase(echoed))) {
            log.warn("Exchange rate read answered an unusable rate currency={}", code);
            return new Unavailable("bad_rate");
        }
        return new Rate(code, rate, uuid(text(node, "rateId")), instant(text(node, "effectiveFrom")),
                text(node, "source"));
    }

    private JsonNode parse(InputStream body) {
        if (body == null) {
            return null;
        }
        try {
            byte[] bytes = body.readAllBytes();
            if (bytes.length == 0) {
                return null;
            }
            return mapper.readTree(bytes);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static BigDecimal decimal(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        try {
            return v.isNumber() ? v.decimalValue() : new BigDecimal(v.asText().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static UUID uuid(String raw) {
        try {
            return raw == null ? null : UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Instant instant(String raw) {
        try {
            return raw == null ? null : Instant.parse(raw.trim());
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
