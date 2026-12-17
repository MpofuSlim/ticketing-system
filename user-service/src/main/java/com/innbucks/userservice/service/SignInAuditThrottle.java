package com.innbucks.userservice.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Decides whether an ANONYMOUS failed sign-in goes on the audit chain (FC-111,
 * owner decision 2026-12-17: one row per address and reason every 10 minutes).
 *
 * <p>An unknown name, a locked address, a pending registration, a deactivated
 * account and a support-portal agent each used to write a permanent audit row
 * per attempt. The chain is permanent and serialised on one head row, so a bot
 * spread over many addresses could grow it without limit and slow every audited
 * write behind it. Now, per fixed window, at most ONE such refusal per
 * (reason, client address) and at most {@code maxPerWindow} in all are
 * audited. Every refusal is still counted on {@code security.auth.login.failure},
 * so the rate is never lost, only the rows. A wrong password on a real account
 * is not throttled: the lock already bounds it, and those rows are the evidence
 * of a guessing attack on that account.
 *
 * <p>The same shape as device security's {@code PartnerKeyAuditThrottle}
 * (FC-86). Per replica, in memory, by design: a restart costs at most one more
 * row per source. Memory is bounded by {@code maxPerWindow}: a source is
 * remembered only when it is audited. Metric {@value #METRIC}{@code {outcome}},
 * both outcomes registered at zero.
 */
@Component
public class SignInAuditThrottle {

    public static final String METRIC = "user.signin_audit";

    private final Clock clock;
    private final long windowMillis;
    private final int maxPerWindow;

    private final Object rollLock = new Object();
    private volatile long windowStart;
    private volatile ConcurrentHashMap<String, Boolean> seen = new ConcurrentHashMap<>();
    private volatile AtomicInteger recorded = new AtomicInteger();

    private Counter recordedCounter;
    private Counter suppressedCounter;

    @Autowired
    public SignInAuditThrottle(@Value("${auth.signin-audit.window:PT10M}") Duration window,
                               @Value("${auth.signin-audit.max-per-window:500}") int maxPerWindow) {
        this(Clock.systemUTC(), window, maxPerWindow);
    }

    SignInAuditThrottle(Clock clock, Duration window, int maxPerWindow) {
        this.clock = clock;
        Duration w = window == null || window.isNegative() || window.isZero() ? Duration.ofMinutes(10) : window;
        this.windowMillis = w.toMillis();
        this.maxPerWindow = Math.max(0, maxPerWindow);
        this.windowStart = clock.millis();
    }

    @Autowired(required = false)
    void setMeterRegistry(MeterRegistry registry) {
        if (registry == null) return;
        recordedCounter = Counter.builder(METRIC)
                .description("Anonymous failed sign-ins, by whether this one was written to the audit chain")
                .tag("outcome", "recorded").register(registry);
        suppressedCounter = Counter.builder(METRIC)
                .description("Anonymous failed sign-ins, by whether this one was written to the audit chain")
                .tag("outcome", "suppressed").register(registry);
    }

    /** True when this refusal should be written to the audit chain. Never throws. */
    public boolean shouldRecord(String reason, String addressKey) {
        boolean record = decide((reason == null ? "" : reason) + "|" + (addressKey == null ? "" : addressKey));
        Counter c = record ? recordedCounter : suppressedCounter;
        if (c != null) c.increment();
        return record;
    }

    private boolean decide(String source) {
        long now = clock.millis();
        if (now - windowStart >= windowMillis) {
            synchronized (rollLock) {
                if (now - windowStart >= windowMillis) {
                    seen = new ConcurrentHashMap<>();
                    recorded = new AtomicInteger();
                    windowStart = now;
                }
            }
        }
        AtomicInteger count = recorded;
        if (count.get() >= maxPerWindow) {
            return false;
        }
        if (seen.putIfAbsent(source, Boolean.TRUE) != null) {
            return false;
        }
        return count.incrementAndGet() <= maxPerWindow;
    }
}
