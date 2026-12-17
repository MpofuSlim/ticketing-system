package com.innbucks.userservice.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link UnauditedRefusals}: every pair registered at 0, and counting never throws. */
class UnauditedRefusalsTest {

    @Test
    void everyPair_isRegisteredAtZero_withItsPrometheusTags() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        new UnauditedRefusals().setMeterRegistry(meters);

        assertThat(meters.get(UnauditedRefusals.METRIC).counters()).hasSize(UnauditedRefusals.Kind.values().length);
        for (String[] pair : new String[][]{{"login", "unknown_identifier"}, {"exchange", "bad_assertion"},
                {"gate_sign_in", "wrong_code"}, {"logout", "already_revoked"}}) {
            assertThat(meters.get(UnauditedRefusals.METRIC).tag("endpoint", pair[0]).tag("reason", pair[1])
                    .counter().count()).isZero();
        }
    }

    @Test
    void count_movesOnlyItsOwnPair() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        UnauditedRefusals refusals =
                new UnauditedRefusals(Clock.fixed(Instant.parse("2026-12-17T10:00:00Z"), ZoneOffset.UTC));
        refusals.setMeterRegistry(meters);

        for (int i = 0; i < 1000; i++) refusals.count(UnauditedRefusals.Kind.EXCHANGE_BAD_ASSERTION);

        assertThat(meters.get(UnauditedRefusals.METRIC).tag("reason", "bad_assertion").counter().count())
                .isEqualTo(1000);
        assertThat(meters.get(UnauditedRefusals.METRIC).tag("reason", "unknown_identifier").counter().count())
                .isZero();
    }

    @Test
    void withNoRegistry_countingIsANoOp_andNeverThrows() {
        new UnauditedRefusals().count(UnauditedRefusals.Kind.LOGOUT_ALREADY_REVOKED);
    }
}
