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
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link OtpCellCeiling}'s script against a REAL Redis: the ceiling holds, a
 * refusal counts nothing, and the key carries its TTL (CLAUDE.md, "Redis —
 * noeviction"). Pure JUnit + Testcontainers; skipped without Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
class OtpCellCeilingRedisIT {

    private static final Instant NOW = Instant.parse("2026-12-16T10:30:00Z");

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
        redis.delete(key());
    }

    private static String key() {
        return OtpCellCeiling.KEY_PREFIX + (NOW.getEpochSecond() / 3600);
    }

    @Test
    void enforce_letsTheCeilingThrough_thenRefuses_andARefusalCountsNothing() {
        OtpCellCeiling ceiling = new OtpCellCeiling(3, "enforce", redis);

        for (int i = 0; i < 3; i++) {
            assertThat(ceiling.claim(NOW).outcome()).isEqualTo(OtpCellCeiling.Outcome.ALLOWED);
        }
        assertThat(ceiling.claim(NOW).refused()).isTrue();
        assertThat(ceiling.claim(NOW).refused()).isTrue();

        assertThat(redis.opsForValue().get(key())).isEqualTo("3");
    }

    @Test
    void theHoursKey_alwaysCarriesItsTtl() {
        new OtpCellCeiling(3, "enforce", redis).claim(NOW);

        Long ttl = redis.getExpire(key(), TimeUnit.MILLISECONDS);
        assertThat(ttl).isPositive().isLessThanOrEqualTo(OtpCellCeiling.KEY_TTL.toMillis());
    }

    @Test
    void aKeyLeftWithoutATtl_isGivenOne() {
        redis.opsForValue().set(key(), "1");

        new OtpCellCeiling(3, "enforce", redis).claim(NOW);

        assertThat(redis.getExpire(key(), TimeUnit.MILLISECONDS)).isPositive();
    }

    @Test
    void watch_countsPastTheCeiling_andNeverRefuses() {
        OtpCellCeiling ceiling = new OtpCellCeiling(2, "watch", redis);

        ceiling.claim(NOW);
        ceiling.claim(NOW);
        assertThat(ceiling.claim(NOW).outcome()).isEqualTo(OtpCellCeiling.Outcome.OVER_CEILING);
        assertThat(redis.opsForValue().get(key())).isEqualTo("3");
    }
}
