package com.innbucks.userservice.notification;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AccountLockAlertGateTest {

    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private AccountLockAlertGate gate;
    private SimpleMeterRegistry registry;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        gate = new AccountLockAlertGate(Duration.ofMinutes(30), redis);
        registry = new SimpleMeterRegistry();
        gate.setMeterRegistry(registry);
    }

    private double count(String outcome) {
        return registry.get(AccountLockAlertGate.METRIC).tag("outcome", outcome).counter().count();
    }

    @Test
    void theFirstLockInTheWindowAlerts_withTheKeysTtlSetInTheSameCommand() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        assertThat(gate.claim(42L)).isTrue();
        verify(values).setIfAbsent(eq("auth:lockalert:42"), eq("1"), eq(Duration.ofMinutes(30)));
        assertThat(count("sent")).isEqualTo(1);
    }

    @Test
    void anotherLockInTheWindow_isCountedNotSent() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        assertThat(gate.claim(42L)).isFalse();
        assertThat(count("suppressed")).isEqualTo(1);
    }

    @Test
    void redisNotAnswering_stillAlerts() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("down"));

        assertThat(gate.claim(42L)).isTrue();
        assertThat(count("unavailable")).isEqualTo(1);
    }

    @Test
    void aNullAnswer_orNoAccount_stillAlerts() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(null);

        assertThat(gate.claim(42L)).isTrue();
        assertThat(gate.claim(null)).isTrue();
        assertThat(count("unavailable")).isEqualTo(2);
    }

    @Test
    void aMissingOrZeroWindow_fallsBackTo30Minutes() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        new AccountLockAlertGate(Duration.ZERO, redis).claim(7L);
        verify(values).setIfAbsent(eq("auth:lockalert:7"), eq("1"), eq(Duration.ofMinutes(30)));
    }
}
