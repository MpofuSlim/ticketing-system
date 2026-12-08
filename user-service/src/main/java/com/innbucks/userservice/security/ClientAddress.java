package com.innbucks.userservice.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * FC-92: the caller's address as the host nginx saw it, and the key the auth
 * rate limits count it under.
 *
 * <p>nginx OVERWRITES {@code X-Real-IP} with the address it accepted the
 * connection from (the Cloudflare client, via {@code real_ip}), and the gateway
 * passes it through unchanged while it strips {@code X-Forwarded-For}. So
 * {@code X-Real-IP} is the only per-client address user-service ever sees.
 * {@code AuthController} used to read the left-most {@code X-Forwarded-For},
 * which is never there behind the gateway: it fell back to the remote address,
 * the gateway pod, and the "per-address" login and refresh caps were ONE counter
 * for every caller of the cell. One junk login every 3 seconds locked every
 * Foundry sign-in; one junk refresh a second stopped every session renewing.
 *
 * <p>The rules match the gateway's own key ({@code ClientIpResolver} +
 * {@code RateLimiterConfig.ipKey}):
 * <ul>
 *   <li>The value is parsed as an IPv4 or IPv6 LITERAL, never looked up: a
 *       string with a ':' is an IPv6 literal to {@link InetAddress#getByName}, and
 *       anything else must match the dotted-quad pattern first.</li>
 *   <li>The same value twice is accepted (nginx's {@code proxy_params} quirk);
 *       values that disagree, a list, or a non-literal count as no address.</li>
 *   <li>An IPv6 client is keyed by its /64, the smallest prefix one subscriber
 *       holds, so rotating addresses inside it is not a new bucket per request.
 *       IPv4 and IPv4-mapped IPv6 are keyed whole.</li>
 *   <li>No usable {@code X-Real-IP} (a call that did not come through the edge,
 *       e.g. in-cluster) falls back to the remote address, as before: behind the
 *       gateway that is the gateway pod, i.e. ONE shared bucket, never a
 *       caller-chosen key. Every fallback is counted on
 *       {@code user.client_ip.fallback{reason=missing|invalid}} (FC-86; both
 *       registered at 0 by {@link #bindMetrics}). {@code missing} also counts
 *       in-cluster calls, which carry no header; {@code invalid} (a list, two
 *       values that disagree, a non-literal) is the one to watch.</li>
 * </ul>
 *
 * <p>FC-86 (2026-12-08): every audit address in user-service and the DTX
 * request address ({@code DeviceSecurityRequests.clientIp}) read here too; none
 * reads {@code X-Forwarded-For} any more.
 */
public final class ClientAddress {

    static final String HEADER = "X-Real-IP";

    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final Pattern IPV6_CHARS = Pattern.compile("^[0-9a-fA-F:.]+$");

    static final String FALLBACK_METRIC = "user.client_ip.fallback";

    private static volatile Counter missing;
    private static volatile Counter invalid;

    private ClientAddress() {
    }

    /** Registers the fallback counters (at 0) on the service's registry. Idempotent. */
    public static void bindMetrics(MeterRegistry registry) {
        if (registry == null) return;
        missing = Counter.builder(FALLBACK_METRIC).tag("reason", "missing")
                .description("Requests with no X-Real-IP; their address fell back to the remote address")
                .register(registry);
        invalid = Counter.builder(FALLBACK_METRIC).tag("reason", "invalid")
                .description("Requests whose X-Real-IP was not one literal address; fell back to the remote address")
                .register(registry);
    }

    private static void countFallback(boolean headerPresent) {
        try {
            Counter c = headerPresent ? invalid : missing;
            if (c != null) c.increment();
        } catch (RuntimeException ignored) {
            // a meter never changes an answer
        }
    }

    /** The address to record (audit): {@code X-Real-IP} when usable, else the remote address. */
    public static String forAudit(HttpServletRequest request) {
        InetAddress real = realIpCounted(request);
        return real != null ? real.getHostAddress() : request.getRemoteAddr();
    }

    /** The key a per-address limit counts the caller under: {@code ip:<v4>}, {@code ip:<v6 /64>}, else {@code peer:<remote>}. */
    public static String rateLimitKey(HttpServletRequest request) {
        InetAddress real = realIpCounted(request);
        if (real == null) {
            return "peer:" + request.getRemoteAddr();
        }
        byte[] bytes = real.getAddress();
        if (real instanceof Inet4Address) {
            return "ip:" + real.getHostAddress();
        }
        StringBuilder key = new StringBuilder("ip:");
        for (int i = 0; i < 8; i += 2) {
            key.append(Integer.toHexString(((bytes[i] & 0xff) << 8) | (bytes[i + 1] & 0xff))).append(':');
        }
        return key.append(":/64").toString();
    }

    /** {@link #realIp}, counting a fallback when it answers null. */
    private static InetAddress realIpCounted(HttpServletRequest request) {
        InetAddress real = realIp(request);
        if (real == null) {
            countFallback(request.getHeaders(HEADER) != null && request.getHeaders(HEADER).hasMoreElements());
        }
        return real;
    }

    /** The one {@code X-Real-IP} literal on the request, or null. Never a DNS lookup. */
    static InetAddress realIp(HttpServletRequest request) {
        java.util.Enumeration<String> headers = request.getHeaders(HEADER);
        List<String> values = headers == null ? List.of() : Collections.list(headers);
        String ip = null;
        for (String v : values) {
            String t = v == null ? "" : v.trim();
            if (t.isEmpty() || t.contains(",")) return null;
            if (ip != null && !ip.equals(t)) return null;
            ip = t;
        }
        return ip == null ? null : literal(ip);
    }

    private static InetAddress literal(String s) {
        try {
            var m = IPV4.matcher(s);
            if (m.matches()) {
                byte[] b = new byte[4];
                for (int i = 0; i < 4; i++) {
                    int v = Integer.parseInt(m.group(i + 1));
                    if (v > 255) return null;
                    b[i] = (byte) v;
                }
                return InetAddress.getByAddress(b);
            }
            if (s.indexOf(':') >= 0 && IPV6_CHARS.matcher(s).matches()) {
                // Contains ':' and only hex digits, ':' and '.': parsed as a literal, never resolved.
                return InetAddress.getByName(s);
            }
            return null;
        } catch (UnknownHostException | NumberFormatException e) {
            return null;
        }
    }
}
