package com.innbucks.userservice.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Brute-force / credential-stuffing gate on the public auth endpoints
 * ({@code /auth/login}, {@code /auth/refresh}, {@code /auth/change-password}).
 *
 * <p>The api-gateway's {@code RequestRateLimiter} keys by JWT subject, so
 * it can't see /auth/** traffic (no token yet at login time, and refresh
 * presents a token that the gateway doesn't validate). Without an
 * application-level limiter, an attacker could fire millions of password
 * guesses or stolen-refresh-token replays at zero cost. This class is
 * that floor.
 *
 * <h2>Counter model</h2>
 *
 * Two dimensions per call:
 * <ul>
 *   <li><b>Per-identifier</b> — bucket keyed by the login identifier
 *       (email or msisdn) AND the caller's address. Slows targeted
 *       brute-force against one account, and never lets one address use up
 *       the account owner's own tries (TIC-186).</li>
 *   <li><b>Per-IP</b> — bucket keyed by the caller's source IP.
 *       Slows a single host spraying many accounts. The key is nginx's
 *       {@code X-Real-IP} ({@code ClientAddress.rateLimitKey}: a literal, an
 *       IPv6 client by its /64; FC-92), never {@code X-Forwarded-For}.</li>
 * </ul>
 *
 * Both counters live in Redis under {@code auth:rl:<kind>:<dimension>:<value>},
 * the identifier's value being its SHA-256 ({@link #identifierRef}), never the
 * identifier itself, and the address bucket is checked first (TIC-183),
 * with the configured TTL (fixed-window), set in the SAME script as the
 * increment ({@link #INCREMENT_IN_WINDOW_LUA}). When either bucket exceeds its
 * cap the call is rejected with a {@link RateLimitedException} carrying
 * the seconds the caller should wait before retrying.
 *
 * <p><b>Redis-down fallback</b>: if Redis is unreachable the limiter does
 * NOT fail open — it falls back to a per-instance in-memory fixed-window
 * counter ({@link #fallbackWindows}) enforcing the same caps. That keeps a
 * throttle in place during a Redis outage (a single host can't get unlimited
 * free attempts) while staying loose enough — per-JVM, so N replicas give an
 * N×max effective cap — that a brief hiccup won't lock honest users out. The
 * auth path itself still enforces correctness (password match / refresh-token
 * rotation / family revocation) as the backstop.
 */
@Service
@Slf4j
public class LoginRateLimiter {

    private static final String KEY_PREFIX = "auth:rl:";

    /**
     * {@code INCR} the window counter and give it its TTL in ONE atomic step;
     * returns the new count. The TTL is set only when the key has none
     * ({@code PTTL < 0}), so a steady stream never extends the window.
     *
     * <p>It used to be {@code INCR} then a separate {@code EXPIRE} when the
     * count came back 1. A failure between the two — the EXPIRE call erroring,
     * the pod dying — left a counter with NO TTL, which locks that account or
     * address out for good once it passes the cap, and under the cell's
     * {@code noeviction} Redis policy never leaves memory either (CLAUDE.md,
     * "Redis — noeviction"). Testing {@code PTTL < 0} rather than
     * {@code count == 1} also heals a counter the old code left TTL-less.
     */
    static final String INCREMENT_IN_WINDOW_LUA = """
            local count = redis.call('INCR', KEYS[1])
            if redis.call('PTTL', KEYS[1]) < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return count
            """;

    static final RedisScript<Long> INCREMENT_IN_WINDOW =
            new DefaultRedisScript<>(INCREMENT_IN_WINDOW_LUA, Long.class);

    private final int loginPerIdentifierMax;
    private final int loginPerIpMax;
    private final Duration loginWindow;

    private final int refreshPerIdentifierMax;
    private final int refreshPerIpMax;
    private final Duration refreshWindow;

    private final StringRedisTemplate redis;

    // A09: rate-limit-hit counter (feeds AuthRateLimitSpike). Field-injected
    // (required=false) so unit tests constructing this directly don't widen;
    // null there => the emit below is skipped.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.innbucks.userservice.config.SecurityMetrics securityMetrics;

    /**
     * Per-instance fixed-window counters used ONLY when Redis is unreachable.
     * Keyed identically to the Redis buckets. Lives in the JVM, so with N
     * user-service replicas the effective cap during a Redis outage is N×max —
     * a deliberately loose floor that still throttles a single-host brute-force,
     * rather than the previous fail-open behaviour that removed the floor
     * entirely. Entries self-expire (lazily on access + a scheduled sweep), so
     * the map is empty whenever Redis is healthy.
     */
    private final ConcurrentHashMap<String, FallbackWindow> fallbackWindows = new ConcurrentHashMap<>();

    public LoginRateLimiter(
            @Value("${innbucks.auth-rate-limit.login.per-identifier-max:5}") int loginPerIdentifierMax,
            @Value("${innbucks.auth-rate-limit.login.per-ip-max:20}") int loginPerIpMax,
            @Value("${innbucks.auth-rate-limit.login.window-seconds:60}") int loginWindowSeconds,
            @Value("${innbucks.auth-rate-limit.refresh.per-identifier-max:10}") int refreshPerIdentifierMax,
            @Value("${innbucks.auth-rate-limit.refresh.per-ip-max:60}") int refreshPerIpMax,
            @Value("${innbucks.auth-rate-limit.refresh.window-seconds:60}") int refreshWindowSeconds,
            StringRedisTemplate redis) {
        validate("login.per-identifier-max", loginPerIdentifierMax);
        validate("login.per-ip-max", loginPerIpMax);
        validate("login.window-seconds", loginWindowSeconds);
        validate("refresh.per-identifier-max", refreshPerIdentifierMax);
        validate("refresh.per-ip-max", refreshPerIpMax);
        validate("refresh.window-seconds", refreshWindowSeconds);
        this.loginPerIdentifierMax = loginPerIdentifierMax;
        this.loginPerIpMax = loginPerIpMax;
        this.loginWindow = Duration.ofSeconds(loginWindowSeconds);
        this.refreshPerIdentifierMax = refreshPerIdentifierMax;
        this.refreshPerIpMax = refreshPerIpMax;
        this.refreshWindow = Duration.ofSeconds(refreshWindowSeconds);
        this.redis = redis;
    }

    /**
     * Pre-call gate for {@code POST /auth/login}. Increments both the
     * per-identifier and per-IP buckets atomically and throws if either
     * is over its cap. The identifier is lower-cased to avoid sibling
     * buckets for {@code Alice@x.com} and {@code alice@x.com}.
     *
     * @param identifier email or msisdn from the login request body;
     *                   {@code null}/blank is treated as a missing-key
     *                   case and only the per-IP bucket is incremented.
     * @param ip         the per-address key, {@code ClientAddress.rateLimitKey}
     *                   (nginx's X-Real-IP; an IPv6 client by its /64, FC-92).
     */
    public void checkLogin(String identifier, String ip) {
        // TIC-186 (owner decision, 2026-12-16): the per-account bucket counts
        // each address on its own. Counted for the account alone, a stranger
        // sending five junk passwords a minute kept its owner answering 429.
        enforce("login", identifier, ip,
                loginPerIdentifierMax, loginPerIpMax, loginWindow);
    }

    /**
     * Pre-call gate for {@code POST /auth/refresh}. Higher cap than
     * login because legitimate FE polls can hit refresh more often
     * (e.g. background app resume after the access token expires).
     *
     * @param identifier JWT subject extracted from the refresh token,
     *                   or {@code null} if the token is malformed / has
     *                   no subject. {@code null} skips the per-identifier
     *                   bucket but still counts the per-IP one — a
     *                   garbage stream of unparseable tokens from one
     *                   host is exactly what we want to throttle.
     */
    public void checkRefresh(String identifier, String ip) {
        // Per address, like the sign-in's (TIC-186): counted for the account alone,
        // one address sending an old token kept the owner's own renewals at 429.
        enforce("refresh", identifier, ip,
                refreshPerIdentifierMax, refreshPerIpMax, refreshWindow);
    }

    /**
     * Pre-call gate for {@code POST /auth/change-password}, on the sign-in's own
     * caps and window but in buckets of its own: each try costs a password hash,
     * like a sign-in, and an honest person needs one or two.
     *
     * @param identifier the token's subject, or {@code null} when it has none (only
     *                   the address is counted then)
     */
    public void checkChangePassword(String identifier, String ip) {
        enforce("change-password", identifier, ip,
                loginPerIdentifierMax, loginPerIpMax, loginWindow);
    }

    private void enforce(String kind, String identifier, String ip,
                         int perIdentifierMax, int perIpMax, Duration window) {
        // Per-IP bucket FIRST (TIC-183). A caller over its address cap is
        // refused before anything about the identifier is written, so a
        // stream of made-up identifiers from one host writes one key, not one
        // key per identifier. Always counted (a known IP signal is always present).
        if (ip != null && !ip.isBlank()) {
            long count = increment(key(kind, "ip", ip), window);
            if (count > perIpMax) {
                log.warn("Auth rate limit hit kind={} dimension=ip ip={} count={} max={}",
                        kind, ip, count, perIpMax);
                if (securityMetrics != null) securityMetrics.rateLimited(kind);
                throw new RateLimitedException(
                        "Too many " + kind + " attempts from this address; try again shortly",
                        (int) window.toSeconds());
            }
        }
        // Per-identifier bucket. Skipped when identifier is missing. Keyed by a
        // hash, never the identifier itself: a key name the caller writes must
        // have a fixed size (TIC-183).
        if (identifier != null && !identifier.isBlank()) {
            long count = increment(key(kind, "id", identifierRef(identifier, ip)), window);
            if (count > perIdentifierMax) {
                log.warn("Auth rate limit hit kind={} dimension=identifier identifier={} count={} max={}",
                        kind, mask(identifier), count, perIdentifierMax);
                if (securityMetrics != null) securityMetrics.rateLimited(kind);
                throw new RateLimitedException(
                        "Too many " + kind + " attempts on this account; try again shortly",
                        (int) window.toSeconds());
            }
        }
    }

    private long increment(String key, Duration ttl) {
        try {
            Long count = redis.execute(INCREMENT_IN_WINDOW, List.of(key), Long.toString(ttl.toMillis()));
            return count == null ? 0L : count;
        } catch (RuntimeException ex) {
            // Redis down, or refusing writes (noeviction at maxmemory answers
            // -OOM) — fall back to the per-instance in-memory limiter instead
            // of failing open. See class javadoc.
            log.error("Redis auth rate-limiter unreachable key={}; using per-instance in-memory fallback", key, ex);
            return incrementInMemory(key, ttl);
        }
    }

    /**
     * Per-instance fixed-window counter, used only when {@link #increment}
     * can't reach Redis. Same window semantics as the Redis path: the first
     * hit in a window stamps the reset time; later hits increment until it
     * elapses, after which the window resets.
     */
    private long incrementInMemory(String key, Duration ttl) {
        long now = System.currentTimeMillis();
        return fallbackWindows.compute(key, (k, cur) -> {
            if (cur == null || now >= cur.resetAtMillis) {
                return new FallbackWindow(now + ttl.toMillis());
            }
            cur.count++;
            return cur;
        }).count;
    }

    /**
     * Evicts elapsed fallback windows so the map can't grow unbounded during a
     * prolonged Redis outage. A no-op (empty map) whenever Redis is healthy.
     */
    @Scheduled(fixedDelayString = "PT1M")
    void purgeFallbackWindows() {
        long now = System.currentTimeMillis();
        fallbackWindows.values().removeIf(w -> now >= w.resetAtMillis);
    }

    /** A per-instance fixed-window counter for the Redis-down fallback. */
    private static final class FallbackWindow {
        private final long resetAtMillis;
        private long count;

        private FallbackWindow(long resetAtMillis) {
            this.resetAtMillis = resetAtMillis;
            this.count = 1;
        }
    }

    private static String key(String kind, String dimension, String value) {
        return KEY_PREFIX + kind + ":" + dimension + ":" + value;
    }

    private static String normalise(String identifier) {
        return identifier.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * The per-identifier bucket's name: the SHA-256 of the normalised
     * identifier, 64 hex characters whatever the caller sent (TIC-183). The
     * identifier used to BE the key name, and the login body is bounded only
     * by the gateway's 2 MiB, so ~100 requests of 2 MB in a minute filled the
     * cell's 256 MB Redis ({@code noeviction}: every write in the cell then
     * fails). It also keeps emails and phone numbers out of Redis key names.
     */
    /**
     * The per-account bucket of one address (TIC-186): the SHA-256 of the
     * normalised identifier and the address together, still 64 hex whatever
     * either holds.
     */
    static String identifierRef(String identifier, String ip) {
        return identifierRef(normalise(identifier) + "\u0000" + (ip == null ? "" : ip));
    }

    static String identifierRef(String identifier) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(normalise(identifier).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    /**
     * Last-4-char tail of the identifier for log lines. Same intent as
     * {@code MsisdnMasking} in payment-service — high-cardinality logs
     * shouldn't carry full phone numbers / emails.
     */
    private static String mask(String identifier) {
        String s = identifier.trim();
        if (s.length() <= 4) return "***";
        return "***" + s.substring(s.length() - 4);
    }

    private static void validate(String name, int value) {
        if (value <= 0) {
            throw new IllegalArgumentException(
                    "innbucks.auth-rate-limit." + name + " must be positive, got " + value);
        }
    }

    /**
     * Carries the retry-after-seconds hint the controller surfaces in
     * the 429 response body. Caller may also set the {@code Retry-After}
     * HTTP header from {@link #getRetryAfterSeconds()}.
     */
    public static class RateLimitedException extends RuntimeException {
        private final int retryAfterSeconds;

        public RateLimitedException(String message, int retryAfterSeconds) {
            super(message);
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public int getRetryAfterSeconds() {
            return retryAfterSeconds;
        }
    }
}
