package com.innbucks.userservice.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The refusals of an UNAUTHENTICATED caller whose input failed before any proof
 * (an unknown identifier, an assertion whose signature never verified, a wrong
 * gate code, a sign-out of a token already signed out) are COUNTED here instead
 * of being written to the audit chain (bot-abuse review, batch 3, 2026-12-17).
 *
 * <p>Why: every audit row takes {@code audit_chain_head}'s row lock
 * ({@code AuditService.appendChained}), so every audited write in the service
 * (logins, role changes, the REQUIRED audits that refuse a change when they
 * cannot be written) queues behind every other. A bot that can write a row per
 * junk request, at no cost to itself, can slow every one of them and fill the
 * chain with rows whose content it chose. A refusal that comes AFTER a proof (a
 * correctly signed assertion replayed, a deactivated account, a wrong password
 * for an account that exists) still writes its row: those are bounded by the
 * proof, or by the per-account limits, and they are what forensics needs.
 *
 * <p>Metric {@value #METRIC}{@code {endpoint,reason}}, every pair registered at
 * zero. At most one WARN line per pair per minute, saying how many there were
 * since the last line, never what was sent.
 */
@Component
@Slf4j
public class UnauditedRefusals {

    public static final String METRIC = "security.audit.skipped";

    /** The closed set of (endpoint, reason) pairs, registered at zero. */
    public enum Kind {
        LOGIN_UNKNOWN_IDENTIFIER("login", "unknown_identifier"),
        EXCHANGE_BAD_ASSERTION("exchange", "bad_assertion"),
        GATE_SIGN_IN_WRONG_CODE("gate_sign_in", "wrong_code"),
        LOGOUT_ALREADY_REVOKED("logout", "already_revoked");

        final String endpoint;
        final String reason;

        Kind(String endpoint, String reason) {
            this.endpoint = endpoint;
            this.reason = reason;
        }
    }

    static final long LOG_EVERY_MILLIS = 60_000;

    private final Clock clock;
    private final Map<Kind, Counter> counters = new ConcurrentHashMap<>();
    private final Map<Kind, AtomicLong> sinceLastLog = new ConcurrentHashMap<>();
    private final Map<Kind, AtomicLong> lastLogAt = new ConcurrentHashMap<>();

    public UnauditedRefusals() {
        this(Clock.systemUTC());
    }

    UnauditedRefusals(Clock clock) {
        this.clock = clock;
        for (Kind k : Kind.values()) {
            sinceLastLog.put(k, new AtomicLong());
            lastLogAt.put(k, new AtomicLong(Long.MIN_VALUE));
        }
    }

    @Autowired(required = false)
    public void setMeterRegistry(MeterRegistry registry) {
        if (registry == null) return;
        for (Kind k : Kind.values()) {
            counters.put(k, Counter.builder(METRIC)
                    .description("Unauthenticated refusals before any proof, counted instead of audited")
                    .tag("endpoint", k.endpoint)
                    .tag("reason", k.reason)
                    .register(registry));
        }
    }

    /** Counts one. Never throws: it runs on the refusal path. */
    public void count(Kind kind) {
        try {
            Counter c = counters.get(kind);
            if (c != null) c.increment();
            sinceLastLog.get(kind).incrementAndGet();
            long now = clock.millis();
            AtomicLong last = lastLogAt.get(kind);
            long previous = last.get();
            if ((previous == Long.MIN_VALUE || now - previous >= LOG_EVERY_MILLIS)
                    && last.compareAndSet(previous, now)) {
                long n = sinceLastLog.get(kind).getAndSet(0);
                log.warn("Unaudited refusals endpoint={} reason={} count={} since the last line "
                        + "(counted, not written to the audit chain)", kind.endpoint, kind.reason, n);
            }
        } catch (RuntimeException ignored) {
            // a counting failure must never change the refusal
        }
    }
}
