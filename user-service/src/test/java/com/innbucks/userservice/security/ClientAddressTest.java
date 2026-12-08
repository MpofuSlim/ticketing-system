package com.innbucks.userservice.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/** FC-92: the per-address auth limits key on nginx's X-Real-IP, never on X-Forwarded-For. */
class ClientAddressTest {

    private static MockHttpServletRequest request(String... realIps) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/auth/login");
        r.setRemoteAddr("10.42.0.17");
        for (String ip : realIps) {
            r.addHeader("X-Real-IP", ip);
        }
        return r;
    }

    @Test
    @DisplayName("two clients behind the gateway get two keys (they used to share the gateway pod's)")
    void twoClients_twoKeys() {
        assertThat(ClientAddress.rateLimitKey(request("41.221.147.12"))).isEqualTo("ip:41.221.147.12");
        assertThat(ClientAddress.rateLimitKey(request("196.27.100.9"))).isEqualTo("ip:196.27.100.9");
    }

    @Test
    @DisplayName("X-Forwarded-For is ignored: the caller chooses it, and the gateway strips it")
    void forwardedFor_isIgnored() {
        MockHttpServletRequest r = request("41.221.147.12");
        r.addHeader("X-Forwarded-For", "6.6.6.6");
        assertThat(ClientAddress.rateLimitKey(r)).isEqualTo("ip:41.221.147.12");
    }

    @Test
    @DisplayName("an IPv6 client is keyed by its /64, so rotating inside it is not a new bucket")
    void ipv6_byItsSlash64() {
        String a = ClientAddress.rateLimitKey(request("2001:db8:1:2::1"));
        String b = ClientAddress.rateLimitKey(request("2001:db8:1:2:ffff:ffff:ffff:fffe"));
        String other = ClientAddress.rateLimitKey(request("2001:db8:1:3::1"));
        assertThat(a).isEqualTo(b).isEqualTo("ip:2001:db8:1:2::/64");
        assertThat(other).isNotEqualTo(a);
    }

    @Test
    @DisplayName("an IPv4-mapped IPv6 address is the IPv4 client, keyed whole")
    void ipv4Mapped_isIpv4() {
        assertThat(ClientAddress.rateLimitKey(request("::ffff:41.221.147.12"))).isEqualTo("ip:41.221.147.12");
    }

    @Test
    @DisplayName("the same value twice (nginx's proxy_params quirk) is one address")
    void sameValueTwice_isAccepted() {
        assertThat(ClientAddress.rateLimitKey(request("41.221.147.12", "41.221.147.12"))).isEqualTo("ip:41.221.147.12");
    }

    @ParameterizedTest
    @ValueSource(strings = {"evil.example", "localhost", "41.221.147.12, 6.6.6.6", "300.1.1.1", "fe80::1%eth0", " ", "1.2.3"})
    @DisplayName("anything that is not one address literal falls back to the remote address, never a lookup")
    void notALiteral_fallsBack(String value) {
        assertThat(ClientAddress.rateLimitKey(request(value))).isEqualTo("peer:10.42.0.17");
        assertThat(ClientAddress.forAudit(request(value))).isEqualTo("10.42.0.17");
    }

    @Test
    @DisplayName("two different values: not trusted, falls back")
    void disagreeingValues_fallBack() {
        assertThat(ClientAddress.rateLimitKey(request("41.221.147.12", "6.6.6.6"))).isEqualTo("peer:10.42.0.17");
    }

    @Test
    @DisplayName("no X-Real-IP (an in-cluster call): the remote address, as before")
    void missing_isTheRemoteAddress() {
        assertThat(ClientAddress.rateLimitKey(request())).isEqualTo("peer:10.42.0.17");
        assertThat(ClientAddress.forAudit(request())).isEqualTo("10.42.0.17");
        assertThat(ClientAddress.forAudit(request("41.221.147.12"))).isEqualTo("41.221.147.12");
    }
}
