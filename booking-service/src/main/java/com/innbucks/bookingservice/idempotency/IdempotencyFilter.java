package com.innbucks.bookingservice.idempotency;

import jakarta.servlet.FilterChain;
import com.innbucks.bookingservice.security.AuthenticatedCaller;
import com.innbucks.bookingservice.util.RequestPaths;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

/**
 * Intercepts mutating requests that carry an {@code Idempotency-Key} header.
 *
 * <p>On a hit, the cached response is replayed byte-for-byte. On a miss the
 * slot is atomically reserved before the request runs; concurrent callers
 * presenting the same key see the reservation and get a 409 instead of
 * both executing. On 2xx the reservation is overwritten by a completed
 * entry that survives for {@link #COMPLETED_TTL_SECONDS}; on non-2xx or
 * exception the reservation is released so a client retry can proceed.
 *
 * <p>Only {@link #CACHED_POST_PATHS} are cached, with a key matching
 * {@link #KEY_SHAPE} (TIC-172). The cache key is namespaced by caller identity
 * (the session's subject or account; a guest by the {@code X-Real-IP} address,
 * and uncached when there is none) so user B cannot replay user A's cached
 * response by guessing or stealing the Idempotency-Key.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    // 24 hours — same as payment-service's filter. The previous 10-min TTL was
    // shorter than realistic payment-processor retry windows: a payment-service
    // call that timed out and retried at minute 11 would find the cache expired,
    // hit the now-CONFIRMED booking, and 409 even though the booking was fine —
    // surfacing to the customer as a false "your booking failed" right after a
    // successful confirm. confirmBooking() is now ALSO idempotent for
    // already-CONFIRMED bookings (returns the existing DTO), so this TTL bump
    // is belt-and-braces: both layers must lapse before a legitimately-retried
    // request could see anything other than the original response.
    static final long COMPLETED_TTL_SECONDS = 24 * 60 * 60;
    static final long RESERVATION_TTL_SECONDS = 30;

    /**
     * TIC-183: a GUEST's entry lives 15 minutes, not 24 hours, and all guests
     * together may store at most {@link #guestBudgetBytes} per window. A guest
     * booking's answer carries a QR image per ticket (tens of KB for 20
     * tickets), and with a 24-hour life one address at the allowed one booking
     * a second filled the cell's Redis ({@code noeviction}) in about two
     * hours; many addresses, in minutes. A guest retries within the minutes
     * of a dropped connection, never a day later. Over the budget, the
     * request still runs and answers normally; only its replay is not kept.
     */
    static final long DEFAULT_GUEST_TTL_SECONDS = 15 * 60;
    static final long DEFAULT_GUEST_BUDGET_BYTES = 32L * 1024 * 1024;

    private long guestTtlSeconds = DEFAULT_GUEST_TTL_SECONDS;
    private long guestBudgetBytes = DEFAULT_GUEST_BUDGET_BYTES;
    private Counter guestNotCached;

    @Autowired
    void setGuestLimits(
            @Value("${app.idempotency.guest-ttl-seconds:900}") long ttlSeconds,
            @Value("${app.idempotency.guest-budget-bytes:33554432}") long budgetBytes) {
        if (ttlSeconds < 60) {
            throw new IllegalArgumentException("app.idempotency.guest-ttl-seconds must be at least 60, got " + ttlSeconds);
        }
        if (budgetBytes < 1024 * 1024) {
            throw new IllegalArgumentException("app.idempotency.guest-budget-bytes must be at least 1 MiB, got " + budgetBytes);
        }
        this.guestTtlSeconds = ttlSeconds;
        this.guestBudgetBytes = budgetBytes;
    }

    @Autowired(required = false)
    void setMeterRegistry(MeterRegistry registry) {
        this.guestNotCached = Counter.builder("booking.idempotency.guest_not_cached")
                .description("Guest answers not kept for replay because the guest budget was full")
                .tag("reason", "budget")
                .register(registry);
    }
    private static final String ANONYMOUS_PRINCIPAL = "anonymousUser";

    private final IdempotencyStore store;

    /**
     * The ONLY paths whose responses are cached (TIC-172): creating a booking
     * and a box office sale. Every other path passes straight through,
     * whatever headers it carries. Cached on any path, a public endpoint that
     * answers 200 to anyone (the promo-code check) let an anonymous caller write
     * a 24-hour Redis entry per request, under a key of any size, and fill the
     * cell's Redis ({@code noeviction}). A new path is cached only by adding it.
     */
    static final Set<String> CACHED_POST_PATHS = Set.of("/bookings", "/bookings/box-office");

    /** A key is a client-minted token (a UUID): bounded, and safe in a log line and a Redis key. */
    static final Pattern KEY_SHAPE = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equalsIgnoreCase(request.getMethod())
                || !CACHED_POST_PATHS.contains(request.getRequestURI())
                || isBlank(request.getHeader(HEADER));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain)
            throws ServletException, IOException {

        String key = request.getHeader(HEADER);
        if (!KEY_SHAPE.matcher(key).matches()) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            response.setContentType("application/json");
            response.getWriter().write("{\"code\":\"400 BAD_REQUEST\","
                    + "\"message\":\"Idempotency-Key must be 1 to 64 letters, digits, '-' or '_' (send a UUID).\","
                    + "\"data\":{\"errorCode\":\"IDEMPOTENCY_KEY_INVALID\"}}");
            log.warn("Idempotency-Key refused (bad shape, length={}) path={}",
                    key.length(), RequestPaths.forLog(request.getRequestURI()));
            return;
        }
        String scope = resolveScope(request);
        if (scope == null) {
            // A guest whose address we cannot read: never one shared scope
            // (one guest would replay another's answer); run it uncached.
            chain.doFilter(request, response);
            return;
        }
        String cacheKey = request.getMethod() + " " + request.getRequestURI() + "#" + scope + "#" + key;

        Optional<IdempotencyEntry> existing = store.get(cacheKey);
        if (existing.isPresent()) {
            IdempotencyEntry entry = existing.get();
            if (entry instanceof IdempotencyEntry.Completed completed) {
                log.info("Idempotency hit key={} scope={} method={} path={} replayStatus={}",
                        key, scope, request.getMethod(), RequestPaths.forLog(request.getRequestURI()),
                        completed.response().status());
                replay(completed.response(), response);
                return;
            }
            // Reserved: another request with this key is in flight.
            log.info("Idempotency in-progress key={} scope={} method={} path={}",
                    key, scope, request.getMethod(), RequestPaths.forLog(request.getRequestURI()));
            writeConflict(response);
            return;
        }

        if (!store.tryReserve(cacheKey, RESERVATION_TTL_SECONDS)) {
            // Lost a race between get() and tryReserve(): another caller
            // claimed the slot in between.
            log.info("Idempotency reservation lost key={} scope={} method={} path={}",
                    key, scope, request.getMethod(), RequestPaths.forLog(request.getRequestURI()));
            writeConflict(response);
            return;
        }

        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        boolean stored = false;
        try {
            chain.doFilter(request, wrapper);
            if (wrapper.getStatus() >= 200 && wrapper.getStatus() < 300) {
                StoredResponse snapshot = new StoredResponse(
                        wrapper.getStatus(),
                        wrapper.getContentType(),
                        wrapper.getContentAsByteArray()
                );
                stored = scope.startsWith("ip:")
                        ? storeGuestCompleted(cacheKey, snapshot, key, scope)
                        : storeCompleted(cacheKey, snapshot, key, scope, COMPLETED_TTL_SECONDS);
            }
        } finally {
            if (!stored) {
                try {
                    store.release(cacheKey);
                } catch (Exception e) {
                    log.warn("Failed to release idempotency reservation cacheKey={}", cacheKey, e);
                }
            }
            wrapper.copyBodyToResponse();
        }
    }

    /**
     * Records the completed response, best-effort. The request has ALREADY run
     * and committed, so a store that cannot take the write (Redis down, or
     * refusing writes at maxmemory under the cell's {@code noeviction} policy —
     * CLAUDE.md, "Redis — noeviction") must not turn that success into an error:
     * the caller gets its real response, and the reservation is released by the
     * caller's {@code finally}, so a retry with this key runs again rather than
     * being answered 409 for the rest of the reservation's TTL.
     *
     * <p>A write that got no answer in time is different: Redis may still apply
     * it, so the key is left as it is. Deleting it could remove the stored
     * answer, and a retry would then book again. If the write never lands, the
     * reservation lapses by itself within {@link #RESERVATION_TTL_SECONDS}.
     *
     * @return whether to leave the key as it is (stored, or perhaps stored);
     *         false = nothing was stored, release the reservation
     */
    private boolean storeCompleted(String cacheKey, StoredResponse snapshot, String key, String scope,
                                   long ttlSeconds) {
        try {
            store.put(cacheKey, snapshot, ttlSeconds);
            log.debug("Idempotency cache store key={} scope={} status={}", key, scope, snapshot.status());
            return true;
        } catch (QueryTimeoutException e) {
            log.warn("Idempotency cache store UNANSWERED key={} scope={} status={}; the response is delivered "
                    + "and the key is left as it is", key, scope, snapshot.status());
            return true;
        } catch (RuntimeException e) {
            log.warn("Idempotency cache store FAILED key={} scope={} status={}; the response is delivered, "
                    + "but a retry with this key will run again", key, scope, snapshot.status(), e);
            return false;
        }
    }

    /**
     * A guest's answer, kept for {@link #guestTtlSeconds} only, and only while
     * the cell-wide guest budget has room (TIC-183). The charge is the stored
     * size: the body is base64 in the stored JSON (4/3), plus the envelope.
     */
    private boolean storeGuestCompleted(String cacheKey, StoredResponse snapshot, String key, String scope) {
        long bytes = (snapshot.body() == null ? 0 : (long) snapshot.body().length) * 4 / 3 + 512;
        boolean fits;
        try {
            fits = store.claimGuestBudget(bytes, guestBudgetBytes, guestTtlSeconds);
        } catch (RuntimeException e) {
            log.warn("Idempotency guest budget unreadable key={} scope={}; the response is delivered uncached",
                    key, scope, e);
            return false;
        }
        if (!fits) {
            if (guestNotCached != null) guestNotCached.increment();
            log.warn("Idempotency guest budget full key={} scope={} bytes={}; the response is delivered uncached",
                    key, scope, bytes);
            return false;
        }
        return storeCompleted(cacheKey, snapshot, key, scope, guestTtlSeconds);
    }

    private void replay(StoredResponse prior, HttpServletResponse response) throws IOException {
        response.setStatus(prior.status());
        if (prior.contentType() != null) {
            response.setContentType(prior.contentType());
        }
        response.getOutputStream().write(prior.body());
        response.getOutputStream().flush();
    }

    private void writeConflict(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_CONFLICT);
        response.setContentType("application/json");
        response.setHeader("Retry-After", "5");
        response.getWriter().write(
                "{\"code\":\"REQUEST_IN_PROGRESS\","
                        + "\"message\":\"Another request with this Idempotency-Key is in progress; retry shortly\","
                        + "\"data\":null}"
        );
    }

    /**
     * Namespace the cache by caller identity so user B can't replay user A's
     * cached response with a known/guessed Idempotency-Key. Authenticated
     * callers scope by JWT subject; guests by their X-Real-IP address, or not
     * at all (null) when there is none to read.
     */
    private String resolveScope(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null
                && auth.isAuthenticated()
                && auth.getPrincipal() != null
                && !ANONYMOUS_PRINCIPAL.equals(auth.getPrincipal())) {
            String name = auth.getName();
            if (name != null && !name.isBlank()) {
                return "user:" + name;
            }
        }
        // A session with a subject is scoped above: user-service sets it to the
        // email, else the phone number, so an InnBucks app session is
        // "user:<phone>". A signed token with NO subject is not one it mints,
        // but if one arrived it would fall to the IP scope, and behind the
        // gateway every caller's address is the gateway's: one shared scope
        // in which any such caller could replay another's response by its key
        // (a box office sale's answer names its buyer). Its account id is as
        // good a scope, so that is the backstop.
        UUID userUuid = auth == null ? null : AuthenticatedCaller.userUuid(auth);
        if (userUuid != null) {
            return "account:" + userUuid;
        }
        String ip = realIp(request);
        return ip == null ? null : "ip:" + ip;
    }

    /**
     * TIC-172: a guest is scoped by the address nginx puts in {@code X-Real-IP}
     * (the gateway passes it through; it strips {@code X-Forwarded-For}, and the
     * remote address is the gateway pod's, so both put every guest in one
     * scope). Accepted only as an address literal, the same value if repeated,
     * never looked up; an IPv6 address is scoped by its /64. Anything else is
     * null: the request runs uncached.
     */
    static String realIp(HttpServletRequest request) {
        java.util.Enumeration<String> headers = request.getHeaders("X-Real-IP");
        String value = null;
        if (headers == null) return null;
        while (headers.hasMoreElements()) {
            for (String part : headers.nextElement().split(",")) {
                String v = part.trim();
                if (v.isEmpty()) continue;
                if (value != null && !value.equals(v)) return null;
                value = v;
            }
        }
        if (value == null) return null;
        if (IPV4.matcher(value).matches()) return value;
        if (value.indexOf(':') >= 0 && IPV6_CHARS.matcher(value).matches()) {
            try {
                // A literal of hex digits, ':' and '.' only: no name to resolve.
                java.net.InetAddress a = java.net.InetAddress.getByName(value);
                if (a instanceof java.net.Inet6Address) {
                    byte[] b = a.getAddress();
                    return String.format("%x:%x:%x:%x::/64",
                            ((b[0] & 0xff) << 8) | (b[1] & 0xff), ((b[2] & 0xff) << 8) | (b[3] & 0xff),
                            ((b[4] & 0xff) << 8) | (b[5] & 0xff), ((b[6] & 0xff) << 8) | (b[7] & 0xff));
                }
                return a.getHostAddress();
            } catch (java.net.UnknownHostException e) {
                return null;
            }
        }
        return null;
    }

    private static final Pattern IPV4 = Pattern.compile(
            "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$");
    private static final Pattern IPV6_CHARS = Pattern.compile("^[0-9A-Fa-f:.]{2,45}$");

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
