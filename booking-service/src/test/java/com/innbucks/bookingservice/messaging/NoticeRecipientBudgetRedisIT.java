package com.innbucks.bookingservice.messaging;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TIC-187: the per-recipient cancel-notice allowance against a real Redis.
 * Three per window, the fourth refused, every key with a TTL, and no email or
 * phone in a key name. Pure JUnit + Testcontainers; skipped without Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
class NoticeRecipientBudgetRedisIT {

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
        if (factory != null) {
            factory.destroy();
        }
    }

    private NoticeRecipientBudget budget() {
        return new NoticeRecipientBudget(redis, new SimpleMeterRegistry(), 3, Duration.ofHours(24));
    }

    @Test
    void threePerRecipient_theFourthIsRefused_andEachRecipientCountsApart() {
        NoticeRecipientBudget b = budget();
        String victim = "victim-" + UUID.randomUUID() + "@example.com";

        assertThat(b.trySpend(NoticeRecipientBudget.Channel.EMAIL, victim)).isTrue();
        assertThat(b.trySpend(NoticeRecipientBudget.Channel.EMAIL, victim.toUpperCase())).isTrue();
        assertThat(b.trySpend(NoticeRecipientBudget.Channel.EMAIL, " " + victim + " ")).isTrue();
        assertThat(b.trySpend(NoticeRecipientBudget.Channel.EMAIL, victim)).isFalse();

        assertThat(b.trySpend(NoticeRecipientBudget.Channel.EMAIL, "other-" + victim)).isTrue();
        // The same characters as a phone count on their own.
        assertThat(b.trySpend(NoticeRecipientBudget.Channel.PHONE, "+263771" + (100000 + victim.length())))
                .isTrue();
    }

    @Test
    void everyKeyHasATtl_andNoKeyNamesTheRecipient() {
        NoticeRecipientBudget b = budget();
        String phone = "+26377" + (1000000 + (int) (Math.random() * 8_000_000));
        for (int i = 0; i < 5; i++) {
            b.trySpend(NoticeRecipientBudget.Channel.PHONE, phone);
        }
        Set<String> keys = redis.keys(NoticeRecipientBudget.KEY_PREFIX + "*");
        assertThat(keys).isNotEmpty();
        for (String key : keys) {
            assertThat(redis.getExpire(key)).isPositive();
            assertThat(key).doesNotContain(phone.substring(1)).doesNotContain("@");
        }
    }

    @Test
    void aKeyLeftWithoutATtl_getsOneOnTheNextSpend() {
        NoticeRecipientBudget b = budget();
        String email = "stray-" + UUID.randomUUID() + "@example.com";
        String key = NoticeRecipientBudget.key(NoticeRecipientBudget.Channel.EMAIL,
                NoticeRecipientBudget.normalise(NoticeRecipientBudget.Channel.EMAIL, email));
        redis.opsForValue().set(key, "1");

        assertThat(b.trySpend(NoticeRecipientBudget.Channel.EMAIL, email)).isTrue();
        assertThat(redis.getExpire(key)).isPositive();
    }
}
