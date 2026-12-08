package com.innbucks.userservice.security;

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
 *       e.g. in-cluster) falls back to the remote address, as before.</li>
 * </ul>
 */
public final class ClientAddress {

    static final String HEADER = "X-Real-IP";

    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final Pattern IPV6_CHARS = Pattern.compile("^[0-9a-fA-F:.]+$");

    private ClientAddress() {
    }

    /** The address to record (audit): {@code X-Real-IP} when usable, else the remote address. */
    public static String forAudit(HttpServletRequest request) {
        InetAddress real = realIp(request);
        return real != null ? real.getHostAddress() : request.getRemoteAddr();
    }

    /** The key a per-address limit counts the caller under: {@code ip:<v4>}, {@code ip:<v6 /64>}, else {@code peer:<remote>}. */
    public static String rateLimitKey(HttpServletRequest request) {
        InetAddress real = realIp(request);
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

    /** The one {@code X-Real-IP} literal on the request, or null. Never a DNS lookup. */
    static InetAddress realIp(HttpServletRequest request) {
        List<String> values = Collections.list(request.getHeaders(HEADER));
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
