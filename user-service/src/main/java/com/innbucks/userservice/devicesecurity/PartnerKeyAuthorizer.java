package com.innbucks.userservice.devicesecurity;

import com.innbucks.userservice.security.ClientAddress;
import com.innbucks.userservice.service.AuditContext;
import com.innbucks.userservice.service.AuditEventType;
import com.innbucks.userservice.service.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The {@code x-api-key} check for DTX's two external callers: the broker (every
 * app-facing call arrives through it, plus its own login-result and ticket calls)
 * and the *569# USSD service. Neither is a fleet service, so neither gets the
 * fleet's {@code X-Internal-Token}; each has its own key, so a leak of one
 * cannot drive the other's endpoints.
 *
 * <p>Constant-time compare. A blank configured key refuses everything (fail
 * closed). Every refusal is a 401 the controller check produced — never a Spring
 * Security 401 — and is counted on {@code device_security.partner_key_failures}.
 * A refusal lands on the audit chain (path and the presented key's LENGTH only,
 * like {@code InternalTokenAuthorizer}) at most once per caller address per
 * window and at most N per window in all (FC-86, {@link PartnerKeyAuditThrottle}):
 * these paths are public, so auditing every keyless call let anyone add
 * permanent rows to the chain. The audit write can never fail the request.
 */
@Component
@Slf4j
public class PartnerKeyAuthorizer {

    public static final String HEADER = "x-api-key";

    public enum Partner { BROKER, USSD }

    private final DeviceSecurityProperties properties;
    private final AuditService auditService;
    private final DeviceSecurityMetrics metrics;
    private final PartnerKeyAuditThrottle auditThrottle;

    @Autowired
    public PartnerKeyAuthorizer(DeviceSecurityProperties properties, AuditService auditService,
                                DeviceSecurityMetrics metrics) {
        this(properties, auditService, metrics, Clock.systemUTC());
    }

    PartnerKeyAuthorizer(DeviceSecurityProperties properties, AuditService auditService,
                         DeviceSecurityMetrics metrics, Clock clock) {
        this.properties = properties;
        this.auditService = auditService;
        this.metrics = metrics;
        this.auditThrottle = new PartnerKeyAuditThrottle(clock, properties.getPartnerKeyAuditWindow(),
                properties.getPartnerKeyAuditMaxPerWindow());
    }

    /** Throws the 401 unless the request carries this partner's key. */
    public void require(Partner partner, HttpServletRequest request) {
        String expected = partner == Partner.BROKER ? properties.getBrokerApiKey() : properties.getUssdApiKey();
        String presented = request == null ? null : request.getHeader(HEADER);
        String reason = null;
        if (expected == null || expected.isBlank()) {
            reason = "key_not_configured";
            log.warn("Device-security {} key is not configured; refusing {}", partner,
                    request == null ? "" : request.getRequestURI());
        } else if (presented == null || presented.isBlank()) {
            reason = "key_missing";
        } else if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8))) {
            reason = "key_mismatch";
        }
        if (reason == null) return;

        metrics.partnerKeyFailure(partner.name(), reason);
        recordRefusal(partner, reason, presented, request);
        throw new DeviceSecurityException(HttpStatus.UNAUTHORIZED, "invalid_api_key", "Invalid or missing API key.");
    }

    /** Best-effort and throttled: nothing here may stop the 401 being answered. */
    private void recordRefusal(Partner partner, String reason, String presented, HttpServletRequest request) {
        try {
            String source = request == null ? "" : ClientAddress.rateLimitKey(request);
            if (!auditThrottle.shouldRecord(source)) {
                metrics.partnerKeyAudit("suppressed");
                return;
            }
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("partner", partner.name());
            metadata.put("path", request == null ? null : request.getRequestURI());
            metadata.put("presentedKeyLength", presented == null ? 0 : presented.length());
            auditService.recordFailure(AuditEventType.DEVICE_SECURITY_PARTNER_KEY_FAILURE, null,
                    AuditService.ACTOR_TYPE_ANONYMOUS, null, null, reason, metadata,
                    request == null ? AuditContext.none()
                            : new AuditContext(DeviceSecurityRequests.clientIp(request), request.getHeader("User-Agent")));
            metrics.partnerKeyAudit("recorded");
        } catch (RuntimeException e) {
            log.warn("Could not audit a refused {} key: {}", partner, e.toString());
            try {
                metrics.partnerKeyAudit("failed");
            } catch (RuntimeException ignored) {
                // the 401 still goes out
            }
        }
    }
}
