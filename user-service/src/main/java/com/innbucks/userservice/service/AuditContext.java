package com.innbucks.userservice.service;

/**
 * Network-side fields the {@link AuditService} pulls from the HTTP
 * request and stamps into the audit row. Kept tiny on purpose —
 * the service layer stays HTTP-agnostic and the controller
 * captures the values right where they're available.
 *
 * <p>{@link #ipAddress} is nginx's {@code X-Real-IP}, parsed as a literal
 * ({@code ClientAddress.forAudit}), else {@code remoteAddr} (FC-86: never
 * {@code X-Forwarded-For}, which the gateway strips). {@link #userAgent} is the raw header value;
 * the audit table truncates to 512 chars so a malicious caller
 * can't OOM us with a giant UA string.
 *
 * <p>{@link #addressKey} is the caller's per-address key
 * ({@code ClientAddress.rateLimitKey}: an IPv6 client by its /64), which the
 * password step's lockout counts under (TIC-186). Never written to the audit
 * row. {@code null} where no request exists; such calls share one key.
 */
public record AuditContext(String ipAddress, String userAgent, String addressKey) {

    public AuditContext(String ipAddress, String userAgent) {
        this(ipAddress, userAgent, null);
    }

    /** Background jobs / unit tests that don't have an HTTP request. */
    public static AuditContext none() {
        return new AuditContext(null, null, null);
    }
}
