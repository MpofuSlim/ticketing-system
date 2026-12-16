package com.innbucks.apigateway.config;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.cloud.gateway.support.ipresolver.RemoteAddressResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Duration;

/**
 * Resolves the bucket key the gateway's RequestRateLimiter charges against.
 * A request carrying a well-formed JWT is keyed by the token's SHA-256 (so a
 * logged-in user's quota stays consistent across IP changes, and no token is
 * ever stored in Redis); everyone else, including a malformed bearer, is keyed
 * by client IP (TIC-183). Falls back to a single shared "anonymous" bucket if neither
 * is available, which is a deliberately tight quota.
 *
 * <p>Every IP key comes from {@link #gatewayRemoteAddressResolver}, which reads
 * the nginx-set {@code X-Real-IP} ({@link ClientIpResolver}), through
 * {@link #ipKey}, which keys an IPv6 client by its /64. A new IP-keyed resolver
 * must do both, never read {@code X-Forwarded-For} or the request's remote
 * address, and never key on a full IPv6 address.
 */
@Configuration
public class RateLimiterConfig {

    /**
     * Resolves the real client IP for the per-IP rate-limit key: the
     * {@code X-Real-IP} the host nginx sets, parsed as a literal address only.
     *
     * <p>The gateway sits behind Cloudflare and the host nginx, so the socket
     * peer is nginx, not the caller, and {@code X-Forwarded-For} is unusable
     * here: the {@code framework} forward-headers strategy rewrites the remote
     * address from its caller-chosen left-most entry and strips the header.
     * {@link ClientIpResolver} has the full reasoning, and
     * {@code deploy/k8s/README.md} §3 the nginx config it depends on.
     */
    @Bean
    public RemoteAddressResolver gatewayRemoteAddressResolver(MeterRegistry meterRegistry) {
        return new ClientIpResolver(meterRegistry);
    }

    // @Primary so requestRateLimiterGatewayFilterFactory's KeyResolver
    // autowire picks this one as the default. Other KeyResolver beans
    // (e.g. paymentsInnbucksIpKeyResolver below) must be referenced
    // explicitly by name via SpEL in the route YAML
    // (key-resolver: "#{@paymentsInnbucksIpKeyResolver}").
    @Primary
    @Bean
    public KeyResolver gatewayKeyResolver(RemoteAddressResolver gatewayRemoteAddressResolver) {
        return exchange -> {
            String authHeader = exchange.getRequest()
                    .getHeaders()
                    .getFirst(HttpHeaders.AUTHORIZATION);
            String token = wellFormedBearer(authHeader);
            if (token != null) {
                // One bucket per token, named by its hash (TIC-183).
                return Mono.just("token:" + sha256Hex(token));
            }
            return ipKey(gatewayRemoteAddressResolver, exchange, "anonymous");
        };
    }

    /** A JWT is three base64url segments joined by dots, and nothing else. */
    private static final java.util.regex.Pattern JWT_SHAPE =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");

    /** Longer than any token the fleet mints; a longer value is no token of ours. */
    static final int MAX_TOKEN_CHARS = 4096;

    /**
     * The bearer token when the header carries a well-formed JWT of a sane
     * length, else null (TIC-183). The gateway verifies no token, and the key
     * used to be the raw header: any made-up value bought a fresh bucket, and
     * each request stored up to 8 KB of caller-chosen text as two Redis key
     * names (enough requests filled the cell's Redis, and live tokens sat in
     * Redis and its AOF in the clear). A value that is not JWT-shaped now falls
     * to the caller's address; that includes a real token with characters
     * appended (jjwt still verifies some of those, so they would otherwise each
     * get a bucket of their own).
     */
    static String wellFormedBearer(String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return null;
        }
        String token = authHeader.substring(7);
        if (token.isEmpty() || token.length() > MAX_TOKEN_CHARS || !JWT_SHAPE.matcher(token).matches()) {
            return null;
        }
        return token;
    }

    /** SHA-256 in hex: a fixed-size key name that never carries the token itself. */
    static String sha256Hex(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    /**
     * IP-ONLY resolver for the public, no-bearer checkout route
     * (POST /payments/innbucks). The default {@link #gatewayKeyResolver}
     * also falls back to IP when there's no bearer, but that fallback chain
     * is implicit — a future refactor that drops the IP arm (or shares the
     * route with a bearer-keyed flow) would silently widen the bucket. This
     * resolver hardcodes IP-keying so the public payment-initiation route
     * cannot be widened by accident. Falls back to a deliberately tight
     * shared "anonymous" bucket only when the remote address is genuinely
     * unresolvable (defensive — shouldn't happen behind a real proxy).
     */
    @Bean
    public KeyResolver paymentsInnbucksIpKeyResolver(RemoteAddressResolver gatewayRemoteAddressResolver) {
        return exchange -> ipKey(gatewayRemoteAddressResolver, exchange, "anonymous-payments-innbucks");
    }

    /**
     * IP-ONLY resolver for the pre-auth abuse-sensitive routes (OTP, MFA,
     * forgot/reset-password). These routes were previously on the default
     * {@link #gatewayKeyResolver}, on the assumption that pre-auth calls carry
     * no bearer and therefore fall through to the IP arm. That assumption is
     * attacker-controlled: the default resolver keys on the RAW Authorization
     * header without validating it, so a caller who attaches a rotating
     * garbage {@code Bearer} value mints a fresh bucket per request and the
     * per-IP cap — the only fleet-level control on real-money SMS sends —
     * never engages. Hardcoding IP-keying here closes that bypass the same way
     * {@link #paymentsInnbucksIpKeyResolver} does for the public checkout
     * route.
     *
     * <p>Trade-off (deliberate): callers behind one shared NAT share a bucket
     * on these routes. They are low-frequency, human-paced actions and the
     * replenish/burst is env-tunable ({@code AUTH_OTP_RATE_LIMIT_*}), so a
     * shared office IP tripping the cap is throttled, not locked out — and the
     * per-account / per-msisdn caps downstream are unaffected.
     */
    @Bean
    public KeyResolver preAuthIpKeyResolver(RemoteAddressResolver gatewayRemoteAddressResolver) {
        return exchange -> ipKey(gatewayRemoteAddressResolver, exchange, "anonymous-pre-auth");
    }

    /**
     * The on-sale queue's status check (TIC-52): keyed on the
     * {@code X-Queue-Token} the join handed out, so buyers behind one carrier
     * address are not throttled as one. A missing or malformed token (not 32
     * hex characters) falls back to the IP key, so rotating garbage values
     * buys nothing beyond what a real token gives. Rotating REAL tokens means
     * joining again, which the IP-keyed, fail-safe join route caps.
     */
    @Bean
    public KeyResolver queueTokenKeyResolver(RemoteAddressResolver gatewayRemoteAddressResolver) {
        return exchange -> {
            String token = exchange.getRequest().getHeaders().getFirst("X-Queue-Token");
            if (token != null && QUEUE_TOKEN.matcher(token).matches()) {
                return Mono.just("queue:" + token.toLowerCase(java.util.Locale.ROOT));
            }
            return ipKey(gatewayRemoteAddressResolver, exchange, "anonymous-queue");
        };
    }

    private static final java.util.regex.Pattern QUEUE_TOKEN = java.util.regex.Pattern.compile("[0-9a-fA-F]{32}");

    /**
     * {@code ip:<address>} for the client address (an IPv6 client by its /64,
     * {@link ClientIpResolver#bucketAddress}), or {@code fallbackKey} when there
     * is none. An UNRESOLVED address has none: that is what the forward-headers
     * transformer builds from {@code X-Forwarded-For}, and it must never become
     * a key of its own.
     */
    private static Mono<String> ipKey(RemoteAddressResolver resolver, ServerWebExchange exchange,
                                      String fallbackKey) {
        InetSocketAddress remote = resolver.resolve(exchange);
        if (remote != null && remote.getAddress() != null) {
            return Mono.just("ip:" + ClientIpResolver.bucketAddress(remote.getAddress()));
        }
        return Mono.just(fallbackKey);
    }

    /**
     * Fail-SAFE rate limiter for the SMS-cost / payment routes (OWASP A04). It
     * wraps the auto-configured {@link RedisRateLimiter}: Redis stays the
     * cross-instance source of truth, but when Redis is unreachable — where the
     * stock limiter fails OPEN and drops all throttling — it falls back to an
     * in-memory Bucket4j bucket at the SAME replenish/burst the route
     * configured. See {@link ResilientRedisRateLimiter} for the detection and
     * boundedness details.
     *
     * <p>{@code autowireCandidate = false} keeps this bean out of the
     * by-type {@code RateLimiter} injection that Spring Cloud Gateway's
     * {@code RequestRateLimiterGatewayFilterFactory} uses to pick the DEFAULT
     * limiter — so every route that does not opt in explicitly stays on the
     * auto-configured {@code RedisRateLimiter} (fail-open), and login is never
     * throttled by a Redis outage. Routes opt in by name with
     * {@code rate-limiter: "#{@resilientRedisRateLimiter}"}; the SpEL bean
     * reference resolves by name regardless of {@code autowireCandidate}.
     *
     * <p>The bucket map is bounded by {@code max-buckets} (LRU eviction) and
     * {@code bucket-idle-minutes} (idle expiry) so it cannot leak memory under
     * a key-rotating flood during an outage.
     */
    @Bean(autowireCandidate = false)
    public ResilientRedisRateLimiter resilientRedisRateLimiter(
            RedisRateLimiter redisRateLimiter,
            @Value("${innbucks.ratelimit.fallback.max-buckets:50000}") long maxBuckets,
            @Value("${innbucks.ratelimit.fallback.bucket-idle-minutes:10}") long bucketIdleMinutes) {
        return new ResilientRedisRateLimiter(
                redisRateLimiter, maxBuckets, Duration.ofMinutes(bucketIdleMinutes));
    }
}
