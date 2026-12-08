package com.innbucks.userservice.devicesecurity;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Decides whether a refused partner key goes on the audit chain (FC-86).
 *
 * <p>{@code /device-security/**} is reachable from the internet, and the audit
 * chain is permanent and serialised on one head row: auditing every keyless
 * call let anyone add rows at the gateway's rate (about 50 a second) and slow
 * every audited write in user-service behind them. Now, per fixed window, at
 * most ONE refusal per source (the caller's X-Real-IP key, IPv6 by its /64) and
 * at most {@code maxPerWindow} in all are audited. Every refusal is still
 * counted on {@code device_security.partner_key_failures}, so the rate is never
 * lost, only the rows.
 *
 * <p>Per replica, in memory, by design: losing the state on a restart costs at
 * most one more row per source. Memory is bounded by {@code maxPerWindow}: a
 * source is remembered only when it is audited.
 */
final class PartnerKeyAuditThrottle {

    private final Clock clock;
    private final long windowMillis;
    private final int maxPerWindow;

    private final Object rollLock = new Object();
    private volatile long windowStart;
    private volatile ConcurrentHashMap<String, Boolean> seen = new ConcurrentHashMap<>();
    private volatile AtomicInteger recorded = new AtomicInteger();

    PartnerKeyAuditThrottle(Clock clock, Duration window, int maxPerWindow) {
        this.clock = clock;
        this.windowMillis = Math.max(1, (window == null ? Duration.ofMinutes(10) : window).toMillis());
        this.maxPerWindow = Math.max(0, maxPerWindow);
        this.windowStart = clock.millis();
    }

    /** True when this refusal should be written to the audit chain. Never throws. */
    boolean shouldRecord(String source) {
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
        if (seen.putIfAbsent(source == null ? "" : source, Boolean.TRUE) != null) {
            return false;
        }
        return count.incrementAndGet() <= maxPerWindow;
    }
}
