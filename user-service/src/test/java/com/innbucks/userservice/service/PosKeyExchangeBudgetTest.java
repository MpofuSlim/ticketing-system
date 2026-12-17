package com.innbucks.userservice.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link PosKeyExchangeBudget}'s decisions over a mocked Redis. The script runs
 * against a real Redis in {@link PosKeyExchangeBudgetRedisIT}.
 */
class PosKeyExchangeBudgetTest {

    /** 10:30:00 UTC: 30 minutes left in the hour, 13.5 hours left in the UTC day. */
    private static final Instant HALF_PAST = Instant.parse("2026-12-17T10:30:00Z");
    private static final UUID KEY = UUID.fromString("6f1c0d1e-1111-4222-8333-944455556666");

    @SuppressWarnings("unchecked")
    private static void answer(StringRedisTemplate redis, long code, long hour, long day) {
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(List.of(code, hour, day));
    }

    private static PosKeyExchangeBudget budget(String mode, StringRedisTemplate redis, SimpleMeterRegistry meters) {
        PosKeyExchangeBudget b = new PosKeyExchangeBudget(200, 2000, mode, redis);
        b.setMeterRegistry(meters);
        return b;
    }

    private static double count(SimpleMeterRegistry meters, String outcome) {
        return meters.get(PosKeyExchangeBudget.METRIC).tag("outcome", outcome).counter().count();
    }

    @Test
    void everyOutcome_isRegisteredAtZero() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        budget("watch", mock(StringRedisTemplate.class), meters);
        for (String o : List.of("allowed", "refused", "would_refuse", "unavailable", "off")) {
            assertThat(count(meters, o)).as(o).isZero();
        }
    }

    @Test
    void underBothLimits_isAllowed_keyedByTheKeyId_hourAndDay() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, 0, 5, 50);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        assertThat(budget("enforce", redis, meters).claim(KEY, HALF_PAST).outcome())
                .isEqualTo(PosKeyExchangeBudget.Outcome.ALLOWED);
        long hour = HALF_PAST.getEpochSecond() / 3600;
        long day = HALF_PAST.getEpochSecond() / 86400;
        verify(redis).execute(eq(PosKeyExchangeBudget.CLAIM),
                eq(List.of("pos:xchg:h:" + KEY + ":" + hour, "pos:xchg:d:" + KEY + ":" + day)),
                eq(String.valueOf(PosKeyExchangeBudget.HOUR_KEY_TTL.toMillis())),
                eq(String.valueOf(PosKeyExchangeBudget.DAY_KEY_TTL.toMillis())), eq("200"), eq("2000"));
        assertThat(count(meters, "allowed")).isEqualTo(1);
    }

    @Test
    void enforce_hourFull_isRefused_untilTheHourEnds() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, -1, 200, 900);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        PosKeyExchangeBudget.Decision d = budget("enforce", redis, meters).claim(KEY, HALF_PAST);

        assertThat(d.refused()).isTrue();
        assertThat(d.retryAfterSeconds()).isEqualTo(1800);
        assertThat(count(meters, "refused")).isEqualTo(1);
    }

    @Test
    void enforce_dayFull_isRefused_untilTheUtcDayEnds() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, -2, 10, 2000);
        PosKeyExchangeBudget.Decision d = budget("enforce", redis, new SimpleMeterRegistry()).claim(KEY, HALF_PAST);

        assertThat(d.refused()).isTrue();
        assertThat(d.retryAfterSeconds()).isEqualTo(13 * 3600 + 30 * 60);
    }

    @Test
    @SuppressWarnings("unchecked")
    void watch_neverRefuses_handsTheScriptNoLimit_andCountsWhatEnforceWouldRefuse() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, 0, 201, 300);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        PosKeyExchangeBudget.Decision d = budget("watch", redis, meters).claim(KEY, HALF_PAST);

        assertThat(d.refused()).isFalse();
        assertThat(d.outcome()).isEqualTo(PosKeyExchangeBudget.Outcome.WOULD_REFUSE);
        assertThat(count(meters, "would_refuse")).isEqualTo(1);
        verify(redis).execute(any(RedisScript.class), anyList(), anyString(), anyString(), eq("0"), eq("0"));
    }

    @Test
    void watch_overTheDayOnly_isAlsoWouldRefuse() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, 0, 3, 2001);
        assertThat(budget("watch", redis, new SimpleMeterRegistry()).claim(KEY, HALF_PAST).outcome())
                .isEqualTo(PosKeyExchangeBudget.Outcome.WOULD_REFUSE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisDown_letsTheExchangeThrough_andCountsIt() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new RedisConnectionFailureException("down"));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        PosKeyExchangeBudget.Decision d = budget("enforce", redis, meters).claim(KEY, HALF_PAST);

        assertThat(d.refused()).isFalse();
        assertThat(d.outcome()).isEqualTo(PosKeyExchangeBudget.Outcome.UNAVAILABLE);
        assertThat(count(meters, "unavailable")).isEqualTo(1);
    }

    @Test
    void bothLimitsOff_asksNothing() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        PosKeyExchangeBudget b = new PosKeyExchangeBudget(0, 0, "enforce", redis);
        assertThat(b.claim(KEY, HALF_PAST).outcome()).isEqualTo(PosKeyExchangeBudget.Outcome.OFF);
        verifyNoInteractions(redis);
    }

    @Test
    void anUnknownMode_failsTheStart() {
        assertThatThrownBy(() -> new PosKeyExchangeBudget(200, 2000, "refuse", mock(StringRedisTemplate.class)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theShippedDefault_isWatch() throws Exception {
        // The application.yaml default must stay watch: partners see no change
        // until a host chooses enforce (owner decision, 2026-12-16).
        String yaml = new String(PosKeyExchangeBudgetTest.class.getResourceAsStream("/application.yaml")
                .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(yaml).contains("mode: ${POS_KEY_EXCHANGE_BUDGET_MODE:watch}");
    }
}
