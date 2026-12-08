package innbucks.paymentservice.idempotency;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Intercepts mutating requests that carry an {@code Idempotency-Key} header.
 * On a hit, the cached response is replayed byte-for-byte. On a miss the
 * request is executed and the resulting 2xx response is stored under the
 * key for {@link #TTL_SECONDS}.
 *
 * <p>Only a mutating request to one of {@link #CACHED_PATHS}, from a
 * SIGNED-IN caller, is cached (TIC-169); everything else passes straight
 * through. The key must match {@link #KEY_SHAPE} (400
 * {@code idempotency_key_invalid}), and the cache key names the caller, so
 * one caller's key never replays another's response.
 * <ul>
 *   <li><b>{@link #REQUIRED_PATHS}</b> — the header is <b>required</b>. A
 *       missing or blank value returns {@code 400} with
 *       {@code errorCode=idempotency_key_required} before any side effects
 *       run.</li>
 *   <li><b>The other cached paths</b> — the header is optional. A request
 *       without it, or from an anonymous caller, bypasses the filter
 *       ({@code POST /payments} is safe to repeat anyway: one active payment
 *       per order); a signed-in request with it gets the replay protection.</li>
 * </ul>
 *
 * <p>On a cache hit the SHA-256 fingerprint of the inbound body is compared
 * to the fingerprint we stored alongside the cached response. A match
 * replays. A mismatch returns {@code 422} with
 * {@code errorCode=idempotency_conflict} — the standard Stripe-style
 * contract. Without this, a client reusing one key for "$1 transfer"
 * and then "$1000 transfer" would silently get the $1 response back for
 * the second call.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final long TTL_SECONDS = 24 * 60 * 60; // 24h

    /**
     * Paths where the header is required (returns 400 on missing). The
     * retired {@code /payments/transfer} and {@code /payments/withdraw} went
     * with Oradian; {@code /payments/innbucks} is the one left.
     */
    static final Set<String> REQUIRED_PATHS = Set.of("/payments/innbucks");

    /**
     * The ONLY paths whose responses are cached (TIC-169). Every other
     * mutating path passes straight through, whatever headers it carries:
     * above all the partner webhooks ({@code /payments/paynow/result},
     * {@code /payments/ecocash/notify}), which answer 200 to anyone and so let
     * an anonymous caller write a 24-hour entry per request with a key of any
     * size, and fill the cell's Redis (256 MB, {@code noeviction}) in minutes:
     * after which every service's Redis writes fail. A new path is cached only
     * by adding it here.
     */
    static final Set<String> CACHED_PATHS = Set.of("/payments", "/payments/shop-checkout", "/payments/innbucks");

    /** A key is a client-minted token (a UUID): bounded, and nothing a log line or a Redis key name can be hurt by. */
    static final Pattern KEY_SHAPE = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private final IdempotencyStore store;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!MUTATING_METHODS.contains(request.getMethod().toUpperCase())) {
            return true;
        }
        String path = request.getRequestURI();
        if (!CACHED_PATHS.contains(path)) {
            return true;
        }
        // Required paths always go through the filter so a missing header
        // can be rejected with 400 (they are authenticated by SecurityConfig,
        // which runs before this filter).
        if (REQUIRED_PATHS.contains(path)) {
            return false;
        }
        if (isBlank(request.getHeader(HEADER))) {
            return true;
        }
        // An anonymous caller is never cached (TIC-169): its requests would
        // all share one scope, and POST /payments is already safe to repeat
        // (one active payment per order: a repeat answers the open attempt).
        return callerScope() == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain)
            throws ServletException, IOException {

        String key = request.getHeader(HEADER);
        String path = request.getRequestURI();

        if (isBlank(key)) {
            // Only reachable for REQUIRED_PATHS — shouldNotFilter would have
            // bypassed otherwise.
            writeJsonError(response, 400, "400 BAD_REQUEST",
                    "Idempotency-Key header is required for " + path,
                    "idempotency_key_required");
            log.warn("Idempotency-Key missing on required path={} method={}",
                    path, request.getMethod());
            return;
        }

        if (!KEY_SHAPE.matcher(key).matches()) {
            writeJsonError(response, 400, "400 BAD_REQUEST",
                    "Idempotency-Key must be 1 to 64 letters, digits, '-' or '_' (send a UUID)",
                    "idempotency_key_invalid");
            log.warn("Idempotency-Key refused (bad shape, length={}) path={}", key.length(), path);
            return;
        }
        String scope = callerScope();
        if (scope == null) {
            // Only a REQUIRED path reaches here without a caller; SecurityConfig
            // refuses it first, so this is a backstop: run it uncached.
            chain.doFilter(request, response);
            return;
        }

        // Wrap once so the filter can read the body for SHA-256 AND the
        // controller's @RequestBody Jackson reader still sees the bytes.
        CachedBodyHttpServletRequest cachedRequest = new CachedBodyHttpServletRequest(request);
        String bodyHash = sha256Hex(cachedRequest.getCachedBody());

        // Namespace by method + path so the same key used for different
        // endpoints doesn't collide, and by CALLER (TIC-169) so one caller's
        // key can never replay another caller's stored response. The caller
        // is a hash of the session's subject: no email or phone in a key name.
        String cacheKey = request.getMethod() + " " + path + "#" + scope + "#" + key;

        var cached = store.get(cacheKey);
        if (cached.isPresent()) {
            StoredResponse prior = cached.get();
            if (!bodyHash.equals(prior.bodySha256())) {
                writeJsonError(response, 422, "422 UNPROCESSABLE_ENTITY",
                        "Idempotency-Key reused with a different request body — refusing to replay",
                        "idempotency_conflict");
                log.warn("Idempotency conflict key={} method={} path={} cachedHash={} incomingHash={}",
                        key, request.getMethod(), path, prior.bodySha256(), bodyHash);
                return;
            }
            log.info("Idempotency hit key={} method={} path={} replayStatus={}",
                    key, request.getMethod(), path, prior.status());
            response.setStatus(prior.status());
            if (prior.contentType() != null) {
                response.setContentType(prior.contentType());
            }
            response.getOutputStream().write(prior.body());
            response.getOutputStream().flush();
            return;
        }

        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(cachedRequest, wrapper);
        } finally {
            if (wrapper.getStatus() >= 200 && wrapper.getStatus() < 300) {
                StoredResponse snapshot = new StoredResponse(
                        wrapper.getStatus(),
                        wrapper.getContentType(),
                        wrapper.getContentAsByteArray(),
                        bodyHash
                );
                storeCompleted(cacheKey, snapshot, key);
            }
            wrapper.copyBodyToResponse();
        }
    }

    /**
     * Records the response, best-effort. The request has ALREADY run — on
     * {@code POST /payments} a payment code or checkout has been minted — so a
     * store that cannot take the write (Redis down, or refusing writes at
     * maxmemory under the cell's {@code noeviction} policy — CLAUDE.md,
     * "Redis — noeviction") must not replace the real response with a 500 that
     * hides the code from the customer. A retry with this key then runs again
     * and meets the one-payment-per-order guard instead of a replay.
     */
    private void storeCompleted(String cacheKey, StoredResponse snapshot, String key) {
        try {
            store.put(cacheKey, snapshot, TTL_SECONDS);
            log.debug("Idempotency cache store key={} status={} bodyHash={}",
                    key, snapshot.status(), snapshot.bodySha256());
        } catch (RuntimeException e) {
            log.warn("Idempotency cache store FAILED key={} status={}; the response is delivered, "
                    + "but a retry with this key will run again", key, snapshot.status(), e);
        }
    }

    /**
     * The signed-in caller, as a short hash of the session's subject; null for
     * an anonymous caller (no authentication, or Spring's anonymous token).
     */
    static String callerScope() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return null;
        }
        String name = auth.getName();
        if (isBlank(name)) {
            return null;
        }
        return "c" + sha256Hex(name.getBytes(StandardCharsets.UTF_8)).substring(0, 24);
    }

    private static String sha256Hex(byte[] body) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(body));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandated by every JRE; if it's missing we have
            // bigger problems than idempotency.
            throw new IllegalStateException("SHA-256 not available in this JRE", e);
        }
    }

    /**
     * Emit a JSON {@code ApiResult}-shaped error directly to the response,
     * bypassing the controller advice. The filter runs before
     * {@code @RestControllerAdvice} can intervene, so we have to format
     * the envelope by hand to keep the contract consistent.
     */
    private static void writeJsonError(HttpServletResponse response, int status,
                                       String code, String message, String errorCode)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        String body = "{\"code\":\"" + code + "\","
                + "\"message\":\"" + escape(message) + "\","
                + "\"data\":null,"
                + "\"errorCode\":\"" + errorCode + "\"}";
        response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        response.getOutputStream().flush();
    }

    /** Minimal JSON-string escaping for the static error messages above. */
    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
