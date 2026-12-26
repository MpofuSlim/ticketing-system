package com.innbucks.bookingservice.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.bookingservice.idempotency.IdempotencyStore.Budget;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Idempotency-Keys against a real Redis: what one takes, the budgets' script,
 * and an end to every key's life. Pure JUnit + Testcontainers; skipped without
 * Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
class IdempotencyRedisIT {

    private static final String BOOKING = "INN-20261226-4F2A9C";

    @Container
    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static RedisIdempotencyStore store;

    @BeforeAll
    static void connect() {
        factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        factory.afterPropertiesSet();
        factory.start();
        redis = new StringRedisTemplate(factory);
        store = new RedisIdempotencyStore(redis, new ObjectMapper());
    }

    @AfterAll
    static void disconnect() {
        if (factory != null) {
            factory.destroy();
        }
    }

    @BeforeEach
    void empty() {
        redis.execute((RedisCallback<Object>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
    }

    private static String keyOf(String seller) {
        return "POST /bookings/box-office#user:" + seller + "#" + UUID.randomUUID();
    }

    @Test
    void aKey_isReservedOnce_thenNamesItsBooking_andEnds() {
        String key = keyOf("organizer@example.com");
        assertThat(store.get(key)).isEmpty();
        assertThat(store.tryReserve(key, 30)).isTrue();
        assertThat(store.tryReserve(key, 30)).isFalse();
        assertThat(store.get(key)).containsInstanceOf(IdempotencyEntry.Reserved.class);
        assertThat(redis.getExpire(key)).isBetween(1L, 30L);

        store.putMade(key, BOOKING, 86_400);
        assertThat(store.get(key)).isEqualTo(Optional.of(new IdempotencyEntry.Made(BOOKING)));
        assertThat(store.tryReserve(key, 30)).isFalse();
        assertThat(redis.getExpire(key)).isBetween(86_000L, 86_400L);

        store.release(key);
        assertThat(store.get(key)).isEmpty();
    }

    /** A key is charged at least what it takes, or the budgets would not bound anything. */
    @Test
    void whatAKeyIsCharged_coversWhatItTakes() {
        for (String seller : new String[]{"a@b.co", "tawanda.mpofu@innbucks.co.zw", "x".repeat(200) + "@example.com"}) {
            empty();
            int keys = 5_000;
            long before = usedMemory();
            int length = 0;
            for (int i = 0; i < keys; i++) {
                String key = keyOf(seller);
                length = key.length();
                store.putMade(key, BOOKING, 86_400);
            }
            long each = (usedMemory() - before) / keys;
            assertThat(each).as("a key of %s characters", length)
                    .isBetween((length + IdempotencyFilter.ENTRY_BYTES) / 2, length + IdempotencyFilter.ENTRY_BYTES);
        }
    }

    private static long usedMemory() {
        return Long.parseLong(redis.execute((RedisCallback<String>) c ->
                c.serverCommands().info("memory").getProperty("used_memory")));
    }

    @Test
    void aBudget_isSpentUpToItsSize_perWindow_andEachIsItsOwn() {
        assertThat(store.claimBudget(Budget.DAY, 600, 1_000, 86_400)).isTrue();
        assertThat(store.claimBudget(Budget.DAY, 500, 1_000, 86_400)).isFalse();
        assertThat(store.claimBudget(Budget.DAY, 400, 1_000, 86_400)).as("the refused 500 was taken back").isTrue();
        assertThat(store.claimBudget(Budget.DAY, 1, 1_000, 86_400)).isFalse();
        assertThat(store.claimBudget(Budget.BRIEF, 1_000, 1_000, 900)).isTrue();

        // Each counter outlives its window by one, and no key is left without an end.
        assertThat(redis.keys("*")).hasSize(2).allSatisfy(key -> assertThat(redis.getExpire(key)).isPositive());
        assertThat(redis.getExpire(redis.keys(Budget.DAY.prefix + "*").iterator().next()))
                .isBetween(172_700L, 172_800L);
    }
}
