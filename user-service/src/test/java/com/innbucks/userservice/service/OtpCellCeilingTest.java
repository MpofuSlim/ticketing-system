package com.innbucks.userservice.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Instant;
import java.util.List;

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
 * {@link OtpCellCeiling}'s decisions over a mocked Redis. The script itself runs
 * against a real Redis in {@link OtpCellCeilingRedisIT}.
 */
class OtpCellCeilingTest {

    /** 10:30:00 UTC: half an hour left in the clock hour. */
    private static final Instant HALF_PAST = Instant.parse("2026-12-16T10:30:00Z");

    @SuppressWarnings("unchecked")
    private static void answer(StringRedisTemplate redis, Long result) {
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString())).thenReturn(result);
    }

    @Test
    void underTheCeiling_isAllowed_andCountedUnderTheHoursKey() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, 5L);
        OtpCellCeiling ceiling = new OtpCellCeiling(1000, "enforce", redis);

        assertThat(ceiling.claim(HALF_PAST).outcome()).isEqualTo(OtpCellCeiling.Outcome.ALLOWED);
        long hour = HALF_PAST.getEpochSecond() / 3600;
        verify(redis).execute(eq(OtpCellCeiling.CLAIM), eq(List.of("otp:cell:" + hour)),
                eq(String.valueOf(OtpCellCeiling.KEY_TTL.toMillis())), eq("1000"));
    }

    @Test
    void atTheCeiling_isRefused_untilTheHourEnds() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, -1L);
        OtpCellCeiling.Decision d = new OtpCellCeiling(1000, "enforce", redis).claim(HALF_PAST);

        assertThat(d.refused()).isTrue();
        assertThat(d.waitMinutes()).isEqualTo(30);
    }

    @Test
    void inTheHoursLastSeconds_theWaitIsStillAMinute() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, -1L);
        OtpCellCeiling.Decision d = new OtpCellCeiling(1000, "enforce", redis)
                .claim(Instant.parse("2026-12-16T10:59:58Z"));

        assertThat(d.waitMinutes()).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void watchMode_neverRefuses_andCountsSendsPastTheCeiling() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, 1001L);
        OtpCellCeiling ceiling = new OtpCellCeiling(1000, "watch", redis);

        assertThat(ceiling.claim(HALF_PAST).outcome()).isEqualTo(OtpCellCeiling.Outcome.OVER_CEILING);
        // watch hands the script no limit, so it never refuses
        verify(redis).execute(any(RedisScript.class), anyList(), anyString(), eq("0"));
    }

    @Test
    void redisNotAnswering_letsTheCodeGo() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString()))
                .thenThrow(new RedisConnectionFailureException("down"));

        assertThat(new OtpCellCeiling(1000, "enforce", redis).claim(HALF_PAST).outcome())
                .isEqualTo(OtpCellCeiling.Outcome.UNAVAILABLE);
    }

    @Test
    void aCeilingOfZero_isOff_andNeverAsksRedis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);

        assertThat(new OtpCellCeiling(0, "enforce", redis).claim(HALF_PAST).outcome())
                .isEqualTo(OtpCellCeiling.Outcome.OFF);
        verifyNoInteractions(redis);
    }

    @Test
    void anUnknownMode_failsTheStart() {
        assertThatThrownBy(() -> new OtpCellCeiling(1000, "enfroce", mock(StringRedisTemplate.class)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("enforce or watch");
    }

    @Test
    void everyOutcome_isRegisteredAtZero_andCounted() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        answer(redis, -1L);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OtpCellCeiling ceiling = new OtpCellCeiling(1000, "enforce", redis);
        ceiling.setMeterRegistry(registry);

        for (String outcome : List.of("allowed", "refused", "over_ceiling", "unavailable", "off")) {
            assertThat(registry.get(OtpCellCeiling.METRIC).tag("outcome", outcome).counter().count()).isZero();
        }
        ceiling.claim(HALF_PAST);
        assertThat(registry.get(OtpCellCeiling.METRIC).tag("outcome", "refused").counter().count()).isEqualTo(1);
    }

    // ---- peek: the count-only paths (2026-12-17, bot-abuse batch 5) -----------------

    @SuppressWarnings("unchecked")
    private static StringRedisTemplate hourHolds(String count) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        org.springframework.data.redis.core.ValueOperations<String, String> ops =
                mock(org.springframework.data.redis.core.ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get("otp:cell:" + HALF_PAST.getEpochSecond() / 3600)).thenReturn(count);
        return redis;
    }

    @Test
    void peek_atTheCeiling_refusesWithTheSameWaitAClaimGives_andCountsNothing() {
        StringRedisTemplate redis = hourHolds("1000");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OtpCellCeiling ceiling = new OtpCellCeiling(1000, "enforce", redis);
        ceiling.setMeterRegistry(registry);

        OtpCellCeiling.Decision d = ceiling.peek(HALF_PAST);

        assertThat(d.refused()).isTrue();
        assertThat(d.waitMinutes()).isEqualTo(30);
        // Never the claim script, and no code counted on the metric.
        verify(redis, org.mockito.Mockito.never()).execute(any(RedisScript.class), anyList(), anyString(), anyString());
        assertThat(registry.get(OtpCellCeiling.METRIC).tag("outcome", "refused").counter().count()).isZero();
    }

    @Test
    void peek_underTheCeiling_orAnEmptyHour_isAllowed() {
        assertThat(new OtpCellCeiling(1000, "enforce", hourHolds("999")).peek(HALF_PAST).refused()).isFalse();
        assertThat(new OtpCellCeiling(1000, "enforce", hourHolds(null)).peek(HALF_PAST).refused()).isFalse();
    }

    @Test
    void peek_neverRefusesInWatchMode_whenOff_orWhenRedisCannotAnswer() {
        assertThat(new OtpCellCeiling(1000, "watch", hourHolds("5000")).peek(HALF_PAST).refused()).isFalse();
        StringRedisTemplate off = mock(StringRedisTemplate.class);
        assertThat(new OtpCellCeiling(0, "enforce", off).peek(HALF_PAST).refused()).isFalse();
        verifyNoInteractions(off);

        StringRedisTemplate down = mock(StringRedisTemplate.class);
        when(down.opsForValue()).thenThrow(new RedisConnectionFailureException("down"));
        assertThat(new OtpCellCeiling(1000, "enforce", down).peek(HALF_PAST).outcome())
                .isEqualTo(OtpCellCeiling.Outcome.UNAVAILABLE);
    }
}
