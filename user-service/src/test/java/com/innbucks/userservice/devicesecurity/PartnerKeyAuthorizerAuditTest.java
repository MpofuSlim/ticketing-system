package com.innbucks.userservice.devicesecurity;

import com.innbucks.userservice.service.AuditService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * FC-86: a refused partner key on the public {@code /device-security/**} paths
 * is audited at most once per caller address per window and at most N per
 * window in all, every refusal is still counted, and the audit path can never
 * change the 401. Before, every keyless call wrote a permanent audit row.
 */
class PartnerKeyAuthorizerAuditTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-08T10:00:00Z"));
    private final Clock clock = new Clock() {
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    };

    private DeviceSecurityProperties properties;
    private AuditService audit;
    private SimpleMeterRegistry registry;
    private PartnerKeyAuthorizer authorizer;

    @BeforeEach
    void setUp() {
        properties = new DeviceSecurityProperties();
        properties.setBrokerApiKey("broker-key-0123456789");
        properties.setUssdApiKey("ussd-key-0123456789");
        properties.setPartnerKeyAuditWindow(Duration.ofMinutes(10));
        properties.setPartnerKeyAuditMaxPerWindow(3);
        audit = mock(AuditService.class);
        registry = new SimpleMeterRegistry();
        authorizer = new PartnerKeyAuthorizer(properties, audit, new DeviceSecurityMetrics(registry), clock);
    }

    private static MockHttpServletRequest call(String realIp, String key) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/device-security/ussd/unlock");
        r.setRemoteAddr("10.42.0.9");
        if (realIp != null) r.addHeader("X-Real-IP", realIp);
        if (key != null) r.addHeader(PartnerKeyAuthorizer.HEADER, key);
        return r;
    }

    private void refuse(MockHttpServletRequest r) {
        assertThatThrownBy(() -> authorizer.require(PartnerKeyAuthorizer.Partner.USSD, r))
                .isInstanceOf(DeviceSecurityException.class)
                .hasMessageContaining("Invalid or missing API key.");
    }

    private void verifyAudits(int times) {
        verify(audit, times(times)).recordFailure(any(), any(), anyString(), any(), any(), anyString(), any(), any());
    }

    private double counted(String name, String tag, String value) {
        return registry.find(name).tag(tag, value).counters().stream().mapToDouble(c -> c.count()).sum();
    }

    @Test
    @DisplayName("fifty keyless calls from one address: one audit row, fifty counted, fifty 401s")
    void oneAddress_isAuditedOncePerWindow() {
        for (int i = 0; i < 50; i++) refuse(call("41.221.147.12", null));

        verifyAudits(1);
        assertThat(counted("device_security.partner_key_failures", "partner", "USSD")).isEqualTo(50.0);
        assertThat(counted("device_security.partner_key_audit", "outcome", "recorded")).isEqualTo(1.0);
        assertThat(counted("device_security.partner_key_audit", "outcome", "suppressed")).isEqualTo(49.0);
    }

    @Test
    @DisplayName("a caller rotating addresses meets the per-window ceiling; IPv6 by its /64")
    void rotatingAddresses_meetTheCeiling() {
        for (int i = 1; i <= 40; i++) refuse(call("203.0.113." + i, "wrong"));
        verifyAudits(3);

        // One /64 is one source, whatever the low bits.
        properties.setPartnerKeyAuditMaxPerWindow(100);
        authorizer = new PartnerKeyAuthorizer(properties, audit, new DeviceSecurityMetrics(registry), clock);
        for (int i = 1; i <= 20; i++) refuse(call("2001:db8:1:2::" + Integer.toHexString(i), "wrong"));
        verifyAudits(4);
    }

    @Test
    @DisplayName("the next window audits the address again")
    void nextWindow_auditsAgain() {
        refuse(call("41.221.147.12", null));
        refuse(call("41.221.147.12", null));
        now.set(now.get().plus(Duration.ofMinutes(10)));
        refuse(call("41.221.147.12", null));
        verifyAudits(2);
    }

    @Test
    @DisplayName("an audit that throws never changes the 401, and is counted failed")
    void auditFailure_neverFailsTheRequest() {
        doThrow(new IllegalStateException("audit down")).when(audit)
                .recordFailure(any(), any(), anyString(), any(), any(), anyString(), any(), any());

        refuse(call("41.221.147.12", "wrong"));

        assertThat(counted("device_security.partner_key_audit", "outcome", "failed")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("the right key is never counted or audited")
    void rightKey_passes() {
        authorizer.require(PartnerKeyAuthorizer.Partner.USSD, call("41.221.147.12", "ussd-key-0123456789"));
        verifyAudits(0);
        assertThat(counted("device_security.partner_key_failures", "partner", "USSD")).isZero();
    }
}
