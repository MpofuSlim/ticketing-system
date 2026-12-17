package com.innbucks.userservice.service;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PosKeyExchangeBudget}'s script against a REAL Redis: each window holds,
 * a refusal counts nothing, both keys carry their TTL (CLAUDE.md, "Redis —
 * noeviction"), and watch counts on past the limits. Pure JUnit +
 * Testcontainers; skipped without Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
class PosKeyExchangeBudgetRedisIT {

    private static final Instant NOW = Instant.parse("2026-12-17T10:30:00Z");
    private static final UUID KEY = UUID.fromString("6f1c0d1e-1111-4222-8333-944455556666");

    @Container
    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;

    @BeforeAll
    static void connect() {
        factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        factory.afterPropertiesSet();
        factory.start();
        redis = new StringRedisTemplate(factory);
    }

    @AfterAll
    static void disconnect() {
        if (factory != null) factory.destroy();
    }

    @BeforeEach
    void clean() {
        redis.delete(hourKey());
        redis.delete(dayKey());
    }

    private static String hourKey() {
        return PosKeyExchangeBudget.HOUR_PREFIX + KEY + ":" + (NOW.getEpochSecond() / 3600);
    }

    private static String dayKey() {
        return PosKeyExchangeBudget.DAY_PREFIX + KEY + ":" + (NOW.getEpochSecond() / 86400);
    }

    @Test
    void enforce_theHourHolds_andARefusalCountsNothing() {
        PosKeyExchangeBudget budget = new PosKeyExchangeBudget(3, 100, "enforce", redis);
        for (int i = 0; i < 3; i++) {
            assertThat(budget.claim(KEY, NOW).outcome()).isEqualTo(PosKeyExchangeBudget.Outcome.ALLOWED);
        }
        PosKeyExchangeBudget.Decision refused = budget.claim(KEY, NOW);
        assertThat(refused.refused()).isTrue();
        assertThat(refused.retryAfterSeconds()).isEqualTo(1800);
        assertThat(redis.opsForValue().get(hourKey())).isEqualTo("3");
        assertThat(redis.opsForValue().get(dayKey())).isEqualTo("3");
    }

    @Test
    void enforce_theDayHolds() {
        PosKeyExchangeBudget budget = new PosKeyExchangeBudget(100, 2, "enforce", redis);
        budget.claim(KEY, NOW);
        budget.claim(KEY, NOW);
        assertThat(budget.claim(KEY, NOW).refused()).isTrue();
        assertThat(redis.opsForValue().get(dayKey())).isEqualTo("2");
    }

    @Test
    void bothKeys_alwaysCarryTheirTtl_andAStrayIsGivenOne() {
        redis.opsForValue().set(hourKey(), "1");
        new PosKeyExchangeBudget(200, 2000, "enforce", redis).claim(KEY, NOW);

        assertThat(redis.getExpire(hourKey(), TimeUnit.MILLISECONDS))
                .isPositive().isLessThanOrEqualTo(PosKeyExchangeBudget.HOUR_KEY_TTL.toMillis());
        assertThat(redis.getExpire(dayKey(), TimeUnit.MILLISECONDS))
                .isPositive().isLessThanOrEqualTo(PosKeyExchangeBudget.DAY_KEY_TTL.toMillis());
    }

    @Test
    void watch_neverRefuses_andCountsOnPastTheLimit() {
        PosKeyExchangeBudget budget = new PosKeyExchangeBudget(2, 100, "watch", redis);
        budget.claim(KEY, NOW);
        budget.claim(KEY, NOW);
        assertThat(budget.claim(KEY, NOW).outcome()).isEqualTo(PosKeyExchangeBudget.Outcome.WOULD_REFUSE);
        assertThat(redis.opsForValue().get(hourKey())).isEqualTo("3");
    }

    @Test
    void anotherKey_hasItsOwnBudget() {
        PosKeyExchangeBudget budget = new PosKeyExchangeBudget(1, 100, "enforce", redis);
        budget.claim(KEY, NOW);
        assertThat(budget.claim(KEY, NOW).refused()).isTrue();
        UUID other = UUID.randomUUID();
        try {
            assertThat(budget.claim(other, NOW).refused()).isFalse();
        } finally {
            redis.delete(PosKeyExchangeBudget.HOUR_PREFIX + other + ":" + (NOW.getEpochSecond() / 3600));
            redis.delete(PosKeyExchangeBudget.DAY_PREFIX + other + ":" + (NOW.getEpochSecond() / 86400));
        }
    }
}
