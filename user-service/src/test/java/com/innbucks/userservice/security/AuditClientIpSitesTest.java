package com.innbucks.userservice.security;

import com.innbucks.userservice.devicesecurity.DeviceSecurityRequests;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-86: every audit address in user-service, and the DTX request address, is
 * nginx's X-Real-IP (through {@link ClientAddress}), never the left-most
 * X-Forwarded-For, which the caller chooses and the gateway strips. Before, each
 * of these read XFF and recorded every caller as the gateway pod (or wrote a
 * caller-chosen string into the audit chain).
 */
class AuditClientIpSitesTest {

    /** Every class that keeps a private {@code clientIp(HttpServletRequest)} helper for its audit rows. */
    private static final List<String> SITES = List.of(
            "com.innbucks.userservice.controller.StaffInviteController",
            "com.innbucks.userservice.controller.InternalTokenAuthorizer",
            "com.innbucks.userservice.controller.AdminSuperAdminController",
            "com.innbucks.userservice.controller.AdminStaffController",
            "com.innbucks.userservice.controller.AdminRegistrationController",
            "com.innbucks.userservice.controller.AdminUserController",
            "com.innbucks.userservice.controller.RoleAdminController",
            "com.innbucks.userservice.controller.AdminOrganizationController",
            "com.innbucks.userservice.controller.SalesAgentInviteController",
            "com.innbucks.userservice.controller.GateSignInController");

    private static MockHttpServletRequest request() {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/admin/users/7/active");
        r.setRemoteAddr("10.42.0.17");
        r.addHeader("X-Forwarded-For", "6.6.6.6, 10.42.0.1");
        return r;
    }

    private static String clientIp(String className, HttpServletRequest request) throws Exception {
        Method m = Class.forName(className).getDeclaredMethod("clientIp", HttpServletRequest.class);
        m.setAccessible(true);
        return (String) m.invoke(null, request);
    }

    @Test
    @DisplayName("every audit site records nginx's X-Real-IP and ignores a caller's X-Forwarded-For")
    void everySite_readsRealIp() throws Exception {
        for (String site : SITES) {
            MockHttpServletRequest r = request();
            r.addHeader("X-Real-IP", "41.221.147.12");
            assertThat(clientIp(site, r)).as(site).isEqualTo("41.221.147.12");
        }
        MockHttpServletRequest r = request();
        r.addHeader("X-Real-IP", "41.221.147.12");
        assertThat(DeviceSecurityRequests.clientIp(r)).isEqualTo("41.221.147.12");
    }

    @Test
    @DisplayName("no usable X-Real-IP falls back to the remote address, never to X-Forwarded-For or a non-literal")
    void fallback_isTheRemoteAddress() throws Exception {
        for (String site : SITES) {
            assertThat(clientIp(site, request())).as(site).isEqualTo("10.42.0.17");
            MockHttpServletRequest named = request();
            named.addHeader("X-Real-IP", "attacker.example");
            assertThat(clientIp(site, named)).as(site).isEqualTo("10.42.0.17");
        }
        assertThat(DeviceSecurityRequests.clientIp(request())).isEqualTo("10.42.0.17");
    }

    @Test
    @DisplayName("every fallback is counted: missing and invalid, both registered at 0")
    void fallbacks_areCounted() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ClientAddress.bindMetrics(registry);
        assertThat(registry.counter(ClientAddress.FALLBACK_METRIC, "reason", "missing").count()).isZero();
        assertThat(registry.counter(ClientAddress.FALLBACK_METRIC, "reason", "invalid").count()).isZero();

        ClientAddress.forAudit(request());
        MockHttpServletRequest list = request();
        list.addHeader("X-Real-IP", "1.2.3.4, 5.6.7.8");
        ClientAddress.rateLimitKey(list);
        MockHttpServletRequest ok = request();
        ok.addHeader("X-Real-IP", "41.221.147.12");
        ClientAddress.forAudit(ok);

        assertThat(registry.counter(ClientAddress.FALLBACK_METRIC, "reason", "missing").count()).isEqualTo(1.0);
        assertThat(registry.counter(ClientAddress.FALLBACK_METRIC, "reason", "invalid").count()).isEqualTo(1.0);
    }
}
