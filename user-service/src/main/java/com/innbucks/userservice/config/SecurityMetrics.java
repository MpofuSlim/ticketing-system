package com.innbucks.userservice.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Security-abuse metrics for user-service (OWASP A09 — the "monitoring" half).
 *
 * <p>The {@code audit_events} table already records these events for forensics,
 * but a DB table can't drive a Prometheus alert. These counters export the same
 * signals to {@code /actuator/prometheus} so {@code prometheus/alerts.yaml} can
 * page on a failed-login spike, a lockout storm, token replay, or someone
 * probing the internal-token boundary — the cheapest possible early warning for
 * an attack in progress.
 *
 * <p>Names use the {@code security.} prefix so they dashboard/alert separately
 * from business + Spring-default meters. Counter increments are nanosecond-scale
 * atomics — safe to call on the auth hot path. Tagged counters are resolved
 * lazily so callers don't have to enumerate tag values up front (mirrors
 * {@code LoyaltyMetrics.incFraudRejected}).
 */
@Component
public class SecurityMetrics {

    private final MeterRegistry registry;

    private final Counter accountLocked;
    private final Counter accountUnlocked;
    private final Counter tokenReuse;
    private final Counter mfaFailure;
    private final Counter auditIntegrityBroken;
    private final Counter auditChainBroken;
    private final Counter auditWriteFailedBestEffort;
    private final Counter auditWriteFailedRequired;
    private final Counter passwordChanged;
    private final Counter passwordChangeWrong;
    private final Counter passwordChangeLocked;

    /** {@code POST /auth/change-password} by outcome; every series registered at 0. */
    public static final String PASSWORD_CHANGE_METRIC = "security.auth.password_change";

    /** {@code mode} of {@code security.audit.write_failed}: the action went ahead unrecorded. */
    public static final String AUDIT_MODE_BEST_EFFORT = "best_effort";
    /** {@code mode} of {@code security.audit.write_failed}: the action was refused (503). */
    public static final String AUDIT_MODE_REQUIRED = "required";

    public SecurityMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.accountLocked = Counter.builder("security.auth.account.locked")
                .description("Accounts locked after crossing the failed-login threshold")
                .register(registry);
        this.accountUnlocked = Counter.builder("security.auth.account.unlocked")
                .description("Accounts auto-unlocked after the lockout window elapsed")
                .register(registry);
        this.tokenReuse = Counter.builder("security.auth.token.reuse")
                .description("Refresh-token replay detected — the whole family was revoked")
                .register(registry);
        this.mfaFailure = Counter.builder("security.auth.mfa.failure")
                .description("Failed MFA challenge at login (bad TOTP / bad backup code)")
                .register(registry);
        // Integrity signal from the audit-log HMAC verifier. The invariant is
        // zero, so ANY increase is page-worthy — someone altered/deleted an
        // audit row, or the HMAC secret rotated without a re-seal.
        this.auditIntegrityBroken = Counter.builder("security.audit.integrity.broken")
                .description("audit_events rows whose stored HMAC failed verification (tamper signal)")
                .baseUnit("rows")
                .register(registry);
        // Hash-chain break: a row was DELETED, REORDERED, or the tail truncated —
        // the chain link no longer recomputes. Ticket severity (not page like
        // content-tamper above): the surviving rows' content is still intact and
        // a break can also be a benign secret rotation without a re-chain, so it
        // warrants prompt investigation rather than an immediate page.
        this.auditChainBroken = Counter.builder("security.audit.chain.broken")
                .description("audit_events chain links that failed to recompute (deletion/reorder signal)")
                .baseUnit("rows")
                .register(registry);
        // Alerted (AuditWriteFailed on increase()), so BOTH series exist at 0
        // from boot: increase() cannot see a series' first sample, and a
        // counter created by the failure it counts starts at 1 — the alert
        // would miss exactly the first failure per pod, which is the typical
        // case (one lock timeout, one login row lost during a DB blip). Tagged
        // by mode only, so the series set is closed and can be registered up
        // front; the event type is in the AUDIT_WRITE_FAILED log line.
        this.auditWriteFailedBestEffort = auditWriteFailedCounter(AUDIT_MODE_BEST_EFFORT);
        this.auditWriteFailedRequired = auditWriteFailedCounter(AUDIT_MODE_REQUIRED);
        this.passwordChanged = passwordChangeCounter("changed");
        this.passwordChangeWrong = passwordChangeCounter("wrong_password");
        this.passwordChangeLocked = passwordChangeCounter("locked");
    }

    private Counter passwordChangeCounter(String outcome) {
        return Counter.builder(PASSWORD_CHANGE_METRIC)
                .description("POST /auth/change-password by outcome (changed, wrong_password: the current password "
                        + "did not match, locked: refused after too many of those)")
                .tag("outcome", outcome)
                .register(registry);
    }

    private Counter auditWriteFailedCounter(String mode) {
        return Counter.builder("security.audit.write_failed")
                .description("audit_events rows that could not be written, by mode "
                        + "(best_effort: went ahead unrecorded; required: refused with 503)")
                .tag("mode", mode)
                .register(registry);
    }

    /** Failed /auth/login, tagged by reason (unknown_identifier, wrong_password, ...). */
    public void loginFailure(String reason) {
        Counter.builder("security.auth.login.failure")
                .description("Failed logins, grouped by reason")
                .tag("reason", reason == null ? "unknown" : reason)
                .register(registry)
                .increment();
    }

    /** X-Internal-Token rejection on a /users/internal/** endpoint, by reason. */
    public void internalTokenFailure(String reason) {
        Counter.builder("security.auth.internal_token.failure")
                .description("Internal S2S token validation failures, grouped by reason")
                .tag("reason", reason == null ? "unknown" : reason)
                .register(registry)
                .increment();
    }

    /** Rate-limit threshold exceeded, tagged by the throttled endpoint. */
    public void rateLimited(String endpoint) {
        Counter.builder("security.auth.rate_limited")
                .description("Requests rejected by the per-identifier rate limiter, by endpoint")
                .tag("endpoint", endpoint == null ? "unknown" : endpoint)
                .register(registry)
                .increment();
    }

    /** A 403 forbidden — an authenticated principal hit something it may not touch. */
    public void authzDenied(String method) {
        Counter.builder("security.authz.denied")
                .description("Access-denied (403) responses, by HTTP method")
                .tag("method", method == null ? "unknown" : method)
                .register(registry)
                .increment();
    }

    public void accountLocked() {
        accountLocked.increment();
    }

    public void accountUnlocked() {
        accountUnlocked.increment();
    }

    public void tokenReuse() {
        tokenReuse.increment();
    }

    public void mfaFailure() {
        mfaFailure.increment();
    }

    /** A password changed by its owner's session ({@code POST /auth/change-password}). */
    public void passwordChanged() {
        passwordChanged.increment();
    }

    /** A wrong current password there: someone holds the session but not the password. */
    public void passwordChangeWrongPassword() {
        passwordChangeWrong.increment();
    }

    /** A try refused because the account's password change is locked. */
    public void passwordChangeLocked() {
        passwordChangeLocked.increment();
    }

    /**
     * An audit row that could not be written. {@code required = false}
     * ({@code mode=best_effort}): the action went ahead unrecorded (a login, a
     * logout — the audit path must not break them); {@code required = true}
     * ({@code mode=required}): the action was REFUSED with
     * {@code 503 audit_unavailable} because it may not happen unrecorded (a role
     * grant or edit). Either is worth a look; alert {@code AuditWriteFailed}.
     * Which event it was is in the {@code AUDIT_WRITE_FAILED} log line.
     */
    public void auditWriteFailed(boolean required) {
        (required ? auditWriteFailedRequired : auditWriteFailedBestEffort).increment();
    }

    /** Called by the audit-integrity verifier for each row that fails HMAC checking. */
    public void auditIntegrityBroken(long count) {
        if (count > 0) auditIntegrityBroken.increment(count);
    }

    /** Called by the audit-integrity verifier for each broken hash-chain link
     *  (a deleted/reordered/truncated row). Ticket severity — see the counter's
     *  description in the constructor. */
    public void auditChainBroken(long count) {
        if (count > 0) auditChainBroken.increment(count);
    }
}
