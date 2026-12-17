package com.innbucks.userservice.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class SignInAuditThrottleTest {

    /** A clock the test moves by hand. */
    private static final class StepClock extends Clock {
        final AtomicLong millis = new AtomicLong(Instant.parse("2026-12-17T08:00:00Z").toEpochMilli());
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis.get()); }
        @Override public long millis() { return millis.get(); }
    }

    @Test
    void oneRowPerReasonAndAddressPerWindow() {
        SignInAuditThrottle t = new SignInAuditThrottle(new StepClock(), Duration.ofMinutes(10), 500);

        assertThat(t.shouldRecord("unknown_identifier", "ip:203.0.113.7")).isTrue();
        assertThat(t.shouldRecord("unknown_identifier", "ip:203.0.113.7")).isFalse();
        assertThat(t.shouldRecord("account_locked", "ip:203.0.113.7")).isTrue();
        assertThat(t.shouldRecord("unknown_identifier", "ip:198.51.100.9")).isTrue();
    }

    @Test
    void theWindowRollsOver() {
        StepClock clock = new StepClock();
        SignInAuditThrottle t = new SignInAuditThrottle(clock, Duration.ofMinutes(10), 500);
        assertThat(t.shouldRecord("unknown_identifier", "ip:203.0.113.7")).isTrue();

        clock.millis.addAndGet(Duration.ofMinutes(9).toMillis());
        assertThat(t.shouldRecord("unknown_identifier", "ip:203.0.113.7")).isFalse();

        clock.millis.addAndGet(Duration.ofMinutes(1).toMillis());
        assertThat(t.shouldRecord("unknown_identifier", "ip:203.0.113.7")).isTrue();
    }

    @Test
    void atMostMaxPerWindowInAll_soManyAddressesCannotGrowTheChain() {
        SignInAuditThrottle t = new SignInAuditThrottle(new StepClock(), Duration.ofMinutes(10), 3);
        int recorded = 0;
        for (int i = 0; i < 50; i++) {
            if (t.shouldRecord("unknown_identifier", "ip:2001:db8:" + i + "::/64")) recorded++;
        }
        assertThat(recorded).isEqualTo(3);
    }

    @Test
    void aMissingAddressIsOneSource_andBothOutcomesAreCounted() {
        SignInAuditThrottle t = new SignInAuditThrottle(new StepClock(), Duration.ofMinutes(10), 500);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        t.setMeterRegistry(registry);
        assertThat(registry.get(SignInAuditThrottle.METRIC).tag("outcome", "suppressed").counter().count()).isZero();

        assertThat(t.shouldRecord("account_inactive", null)).isTrue();
        assertThat(t.shouldRecord("account_inactive", null)).isFalse();

        assertThat(registry.get(SignInAuditThrottle.METRIC).tag("outcome", "recorded").counter().count()).isEqualTo(1);
        assertThat(registry.get(SignInAuditThrottle.METRIC).tag("outcome", "suppressed").counter().count()).isEqualTo(1);
    }
}
