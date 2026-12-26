package com.innbucks.bookingservice.idempotency;

import com.innbucks.bookingservice.idempotency.IdempotencyStore.Budget;
import com.innbucks.bookingservice.security.AuthenticatedCaller;
import com.innbucks.bookingservice.util.RequestPaths;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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

/**
 * A booking request with an {@code Idempotency-Key} makes one booking, however
 * often it is sent.
 *
 * <p>The key remembers WHICH booking it made, not the answer: an answer names
 * every ticket and carries a QR image for each, and what is kept is kept in the
 * one Redis every service shares ({@code noeviction}: once it is full, every
 * write in the cell fails). The first request reserves its key and runs; the
 * controller says which booking it made ({@link KeyedRequest#made}), and that
 * booking's confirmation number stays under the key. A retry goes on to the
 * controller, which answers with that booking as it is now and makes nothing
 * ({@link KeyedRequest#madeEarlier}). While the first request is still running,
 * another with its key is a 409; one that made no booking gives its key back,
 * so a retry runs.
 *
 * <p>Only {@link #KEYED_POST_PATHS} take a key, of {@link #KEY_SHAPE}
 * (TIC-172). It is namespaced by the caller (the session's subject or account;
 * a guest by the {@code X-Real-IP} address, and with none to read the request
 * just runs), so nobody gets another caller's booking by knowing its key.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";

    /** How long a signed-in caller's key is remembered. A till that was offline retries hours later. */
    static final long DAY_TTL_SECONDS = 24 * 60 * 60;
    static final long RESERVATION_TTL_SECONDS = 30;

    /**
     * What an entry takes in Redis besides its key's characters: the booking's
     * confirmation number and Redis' own bookkeeping, rounded up
     * ({@code IdempotencyRedisIT} measures it).
     */
    static final long ENTRY_BYTES = 256;

    /**
     * Keys remembered for a day may take this much per day (TIC-183 did the same
     * for guests): about 100,000 bookings. Past it a signed-in caller's key is
     * remembered as long as a guest's.
     */
    static final long DEFAULT_DAY_BUDGET_BYTES = 32L * 1024 * 1024;

    /**
     * A GUEST's key is remembered for 15 minutes (TIC-183), and all such keys may
     * take this much in that time: about 50,000 bookings. A guest retries within
     * minutes of a dropped connection, never a day later. Past it the request
     * still runs and answers normally; only its key is not remembered.
     */
    static final long DEFAULT_GUEST_TTL_SECONDS = 15 * 60;
    static final long DEFAULT_GUEST_BUDGET_BYTES = 16L * 1024 * 1024;

    private static final long SMALLEST_BUDGET_BYTES = 1024 * 1024;

    private long dayBudgetBytes = DEFAULT_DAY_BUDGET_BYTES;
    private long guestTtlSeconds = DEFAULT_GUEST_TTL_SECONDS;
    private long guestBudgetBytes = DEFAULT_GUEST_BUDGET_BYTES;
    private Counter dayBudgetFull;
    private Counter guestNotCached;

    @Autowired
    void setLimits(
            @Value("${app.idempotency.day-budget-bytes:33554432}") long dayBudget,
            @Value("${app.idempotency.guest-ttl-seconds:900}") long guestTtl,
            @Value("${app.idempotency.guest-budget-bytes:16777216}") long guestBudget) {
        requireAtLeast(SMALLEST_BUDGET_BYTES, "day-budget-bytes", dayBudget);
        requireAtLeast(60, "guest-ttl-seconds", guestTtl);
        requireAtLeast(SMALLEST_BUDGET_BYTES, "guest-budget-bytes", guestBudget);
        this.dayBudgetBytes = dayBudget;
        this.guestTtlSeconds = guestTtl;
        this.guestBudgetBytes = guestBudget;
    }

    private static void requireAtLeast(long least, String setting, long value) {
        if (value < least) {
            throw new IllegalArgumentException(
                    "app.idempotency." + setting + " must be at least " + least + ", got " + value);
        }
    }

    @Autowired(required = false)
    void setMeterRegistry(MeterRegistry registry) {
        this.dayBudgetFull = Counter.builder("booking.idempotency.day_budget_full")
                .description("Signed-in callers' keys remembered for minutes, not a day: the day's budget was full")
                .register(registry);
        this.guestNotCached = Counter.builder("booking.idempotency.guest_not_cached")
                .description("Keys not remembered because the budget of the short-lived ones was full")
                .tag("reason", "budget")
                .register(registry);
    }

    private static final String ANONYMOUS_PRINCIPAL = "anonymousUser";

    private final IdempotencyStore store;

    /**
     * The ONLY paths that take a key (TIC-172): creating a booking and a box
     * office sale. Every other path passes straight through, whatever headers it
     * carries, so a caller can only have a key remembered by making a booking.
     * A path added here says which booking it made ({@link KeyedRequest}).
     */
    static final Set<String> KEYED_POST_PATHS = Set.of("/bookings", "/bookings/box-office");

    /** A key is a client-minted token (a UUID): bounded, and safe in a log line and a Redis key. */
    static final Pattern KEY_SHAPE = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equalsIgnoreCase(request.getMethod())
                || !KEYED_POST_PATHS.contains(request.getRequestURI())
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
            // (one guest would get another's booking); it just runs.
            chain.doFilter(request, response);
            return;
        }
        String cacheKey = request.getMethod() + " " + request.getRequestURI() + "#" + scope + "#" + key;

        Optional<IdempotencyEntry> existing = store.get(cacheKey);
        if (existing.isPresent()) {
            log.info("Idempotency {} key={} scope={} method={} path={}",
                    existing.get() instanceof IdempotencyEntry.Reserved ? "in-progress" : "hit",
                    key, scope, request.getMethod(), RequestPaths.forLog(request.getRequestURI()));
            switch (existing.get()) {
                case IdempotencyEntry.Made made -> {
                    KeyedRequest.setMadeEarlier(request, made.confirmationNumber());
                    chain.doFilter(request, response);
                }
                case IdempotencyEntry.Completed completed -> replay(completed.response(), response);
                case IdempotencyEntry.Reserved inFlight -> writeConflict(response);
            }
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

        // The answer waits here until the key remembers its booking: whoever
        // has the answer, or lost it on the way, can send the key again.
        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(request, wrapper);
        } finally {
            Optional<String> made = KeyedRequest.madeNow(request);
            if (made.isEmpty() || !remember(cacheKey, made.get(), key, scope)) {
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
     * Keeps the key with the booking it made: a day for a signed-in caller while
     * the day's budget has room, else as long as a guest's while theirs has.
     *
     * @return false when nothing was kept, so the reservation must go
     */
    private boolean remember(String cacheKey, String confirmationNumber, String key, String scope) {
        long bytes = cacheKey.length() + ENTRY_BYTES;
        boolean guest = scope.startsWith("ip:");
        if (!guest) {
            if (hasRoom(Budget.DAY, dayBudgetFull, bytes, dayBudgetBytes, DAY_TTL_SECONDS, false)) {
                return put(cacheKey, confirmationNumber, key, scope, DAY_TTL_SECONDS);
            }
        }
        // A signed-in caller's key is worth a try even when no budget can be read.
        if (hasRoom(Budget.BRIEF, guestNotCached, bytes, guestBudgetBytes, guestTtlSeconds, !guest)) {
            return put(cacheKey, confirmationNumber, key, scope, guestTtlSeconds);
        }
        log.warn("Idempotency key not remembered key={} scope={}; the response is delivered, but a retry with this "
                + "key will run again", key, scope);
        return false;
    }

    /** Whether the budget has room for the entry; {@code unread} when it cannot say. */
    private boolean hasRoom(Budget budget, Counter full, long bytes, long maxBytes, long windowSeconds,
                            boolean unread) {
        try {
            boolean fits = store.claimBudget(budget, bytes, maxBytes, windowSeconds);
            if (!fits && full != null) {
                full.increment();
            }
            return fits;
        } catch (RuntimeException e) {
            log.warn("Idempotency budget {} could not be read", budget, e);
            return unread;
        }
    }

    /**
     * Best effort. The booking is ALREADY made and committed, so a store that
     * cannot take the write (Redis down, or refusing writes at maxmemory) must
     * not turn it into an error: the caller gets its real answer, and the
     * reservation goes, so a retry with this key runs again rather than being
     * answered 409 for the rest of the reservation's life.
     *
     * <p>A write that got no answer in time is different: Redis may still apply
     * it, so the key is left as it is. Deleting it could remove the booking it
     * remembers, and a retry would then book again. If the write never lands,
     * the reservation lapses by itself within {@link #RESERVATION_TTL_SECONDS}.
     *
     * @return whether to leave the key as it is (kept, or perhaps kept)
     */
    private boolean put(String cacheKey, String confirmationNumber, String key, String scope, long ttlSeconds) {
        try {
            store.putMade(cacheKey, confirmationNumber, ttlSeconds);
            log.debug("Idempotency key remembered key={} scope={} ttlSeconds={}", key, scope, ttlSeconds);
            return true;
        } catch (QueryTimeoutException e) {
            log.warn("Idempotency store UNANSWERED key={} scope={}; the response is delivered and the key is left "
                    + "as it is", key, scope);
            return true;
        } catch (RuntimeException e) {
            log.warn("Idempotency store FAILED key={} scope={}; the response is delivered, but a retry with this "
                    + "key will run again", key, scope, e);
            return false;
        }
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
     * Namespace the keys by caller, so nobody gets another caller's booking
     * with a known or guessed Idempotency-Key. Authenticated callers scope by
     * JWT subject; guests by their X-Real-IP address, or not at all (null) when
     * there is none to read.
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
        // in which any such caller could get another's booking by its key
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
     * null: the request just runs.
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
