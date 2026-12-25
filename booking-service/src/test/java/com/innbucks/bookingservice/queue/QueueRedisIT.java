package com.innbucks.bookingservice.queue;

import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.exception.ApiProblemException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The on-sale queue (TIC-52) against a REAL Redis: the Lua scripts a mocked
 * template cannot run. Pure JUnit + Testcontainers, no Spring context; skipped
 * without Docker, run by CI's {@code mvn verify}.
 */
@Testcontainers(disabledWithoutDocker = true)
class QueueRedisIT {

    @Container
    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T06:00:00Z"));
    private final UUID eventId = UUID.randomUUID();
    private final LocalDateTime opens = LocalDateTime.of(2026, 12, 10, 7, 0);
    private QueueStore store;
    private QueueService queue;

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

    @BeforeEach
    void setUp() {
        store = new QueueStore(redis);
        queue = new QueueService(store, new SimpleMeterRegistry(), Duration.ofMinutes(10), Duration.ofDays(7),
                clock);
    }

    private EventSalesWindowDTO window(String status, Integer rate) {
        return EventSalesWindowDTO.builder().eventId(eventId).status(status).salesStartDateTime(opens)
                .queueAdmitPerMinute(rate).build();
    }

    private QueueService.Standing join(String phone) {
        return queue.join(eventId, phone, null, window(EventSalesWindowDTO.NOT_YET_ON_SALE, 60));
    }

    @Test
    void beforeTheOpen_everyoneWaits_thenTheOpenShufflesThem_andTheRateLetsThemThrough() {
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            QueueService.Standing s = join("+26377100000" + i);
            assertThat(s.status()).isEqualTo(QueueService.WAITING_FOR_OPEN);
            assertThat(s.opensAt()).isEqualTo(opens);
            tokens.add(s.queueToken());
        }
        // Before the open the line does not move.
        queue.advance(eventId, window(EventSalesWindowDTO.NOT_YET_ON_SALE, 60));
        clock.set(Instant.parse("2026-12-10T07:00:00Z"));
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 60));
        assertThat(store.admitted(eventId)).isZero();

        // 5 seconds at 60 a minute lets 5 through.
        clock.plus(Duration.ofSeconds(5));
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 60));
        assertThat(store.admitted(eventId)).isEqualTo(5.0);

        int admitted = 0;
        Set<Long> positions = new HashSet<>();
        for (String token : tokens) {
            QueueService.Standing s = queue.status(eventId, token);
            if (QueueService.ADMITTED.equals(s.status())) {
                admitted++;
                assertThat(s.admissionPass()).hasSize(32);
                // Asked again, the same pass.
                assertThat(queue.status(eventId, token).admissionPass()).isEqualTo(s.admissionPass());
            } else {
                assertThat(s.status()).isEqualTo(QueueService.WAITING);
                positions.add(s.position());
                assertThat(s.estimatedWaitSeconds()).isEqualTo(s.position());
            }
        }
        assertThat(admitted).isEqualTo(5);
        assertThat(positions).containsExactlyInAnyOrder(1L, 2L, 3L, 4L, 5L);
    }

    @Test
    void afterTheOpen_itIsFirstComeFirstServed_andTheLineNeverOvershoots() {
        clock.set(Instant.parse("2026-12-10T07:30:00Z"));
        QueueService.Standing first = queue.join(eventId, "+263771000001", null, window(EventSalesWindowDTO.ON_SALE, 60));
        QueueService.Standing second = queue.join(eventId, "+263771000002", null, window(EventSalesWindowDTO.ON_SALE, 60));
        assertThat(first.position()).isEqualTo(1);
        assertThat(second.position()).isEqualTo(2);

        // An hour at 60 a minute, but only 2 in line: it stops at 2.
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 60));
        clock.plus(Duration.ofHours(1));
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 60));
        assertThat(store.admitted(eventId)).isLessThanOrEqualTo(2.0);
        QueueService.Standing third = queue.join(eventId, "+263771000003", null, window(EventSalesWindowDTO.ON_SALE, 60));
        assertThat(third.status()).isEqualTo(QueueService.WAITING);
        assertThat(third.position()).isEqualTo(1);
    }

    @Test
    void aPhoneHasOnePlace_itsTokenGetsItBack_andTheTokenIsNeededToSeeIt() {
        QueueService.Standing joined = join("+263771000009");
        assertThatThrownBy(() -> join("+263771000009"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(QueueService.ALREADY_IN_QUEUE));
        QueueService.Standing again = queue.join(eventId, "+263771000009", joined.queueToken(),
                window(EventSalesWindowDTO.NOT_YET_ON_SALE, 60));
        assertThat(again.status()).isEqualTo(QueueService.WAITING_FOR_OPEN);
        assertThat(again.queueToken()).isNull();

        assertThatThrownBy(() -> queue.status(eventId, "not-a-token"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(QueueService.NOT_IN_QUEUE));
    }

    @Test
    void thePass_isForThisEventAndPhone_untilItRunsOut_thenThePhoneJoinsAgain() {
        clock.set(Instant.parse("2026-12-10T07:30:00Z"));
        QueueService.Standing joined = queue.join(eventId, "+263771000010", null,
                window(EventSalesWindowDTO.ON_SALE, 60));
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 60));
        clock.plus(Duration.ofSeconds(2));
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 60));
        QueueService.Standing turn = queue.status(eventId, joined.queueToken());
        assertThat(turn.status()).isEqualTo(QueueService.ADMITTED);
        String pass = turn.admissionPass();

        queue.requirePass(eventId, "+263771000010", pass);
        assertCode(() -> queue.requirePass(eventId, "+263771000011", pass), QueueService.ADMISSION_PASS_INVALID);
        assertCode(() -> queue.requirePass(UUID.randomUUID(), "+263771000010", pass),
                QueueService.ADMISSION_PASS_INVALID);
        assertCode(() -> queue.requirePass(eventId, "+263771000010", null), QueueService.ADMISSION_PASS_REQUIRED);

        clock.plus(Duration.ofMinutes(11));
        assertCode(() -> queue.requirePass(eventId, "+263771000010", pass), QueueService.ADMISSION_PASS_INVALID);
        assertThat(queue.status(eventId, joined.queueToken()).status()).isEqualTo(QueueService.PASS_EXPIRED);

        // Its turn over, the phone may join again, at the back.
        QueueService.Standing back = queue.join(eventId, "+263771000010", null,
                window(EventSalesWindowDTO.ON_SALE, 60));
        assertThat(back.status()).isEqualTo(QueueService.WAITING);
        assertThat(back.queueToken()).isNotEqualTo(joined.queueToken());
    }

    @Test
    void anEventWithNoQueueOrOver_isForgottenByTheJob() {
        join("+263771000020");
        assertThat(store.queuedEvents()).contains(eventId);
        assertThat(queue.advance(eventId, null)).isTrue();
        assertThat(store.queuedEvents()).contains(eventId);
        assertThat(queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, null))).isFalse();
        assertThat(store.queuedEvents()).doesNotContain(eventId);
    }

    @Test
    void joiningAQueuelessOrClosedEvent_isRefused() {
        assertCode(() -> queue.join(eventId, "+263771000030", null, window(EventSalesWindowDTO.ON_SALE, null)),
                QueueService.NO_QUEUE);
        assertCode(() -> queue.join(eventId, "+263771000030", null, window(EventSalesWindowDTO.ENDED, 60)),
                QueueService.QUEUE_CLOSED);
    }

    @Test
    void fiftyJoinsOfOnePhoneAtOnce_takeOnePlace() throws Exception {
        clock.set(Instant.parse("2026-12-10T07:30:00Z"));
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        queue.join(eventId, "+263771000040", null, window(EventSalesWindowDTO.ON_SALE, 60));
                        return true;
                    } catch (ApiProblemException e) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int joined = 0;
            for (Future<Boolean> f : results) {
                if (f.get(30, TimeUnit.SECONDS)) {
                    joined++;
                }
            }
            assertThat(joined).isEqualTo(1);
            assertThat(redis.opsForZSet().zCard(QueueStore.lineKey(eventId))).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aJoinThatIsNotAnsweredInTime_givesThePlaceBack_soTheNumberCanJoinAgain() {
        clock.set(Instant.parse("2026-12-10T07:30:00Z"));
        String phone = "+263771000060";
        QueueService slow = queueOver(new QueueStore(redis) {
            @Override
            public Join join(UUID event, String joining, String entryHash, Double preOpenScore, long nowMillis,
                             Config config, Duration ttl) {
                super.join(event, joining, entryHash, preOpenScore, nowMillis, config, ttl);
                throw new QueryTimeoutException("Redis command timed out");
            }
        });

        assertCode(() -> slow.join(eventId, phone, null, window(EventSalesWindowDTO.ON_SALE, 60)),
                QueueService.QUEUE_UNAVAILABLE);

        assertThat(store.entryOf(eventId, phone)).isEmpty();
        assertThat(redis.keys("bq:{" + eventId + "}:entry:*")).isEmpty();
        assertThat(queue.join(eventId, phone, null, window(EventSalesWindowDTO.ON_SALE, 60)).position())
                .isEqualTo(1);
    }

    @Test
    void aJoinWhosePlaceCannotBeRead_isGivenBackToo_andTheOthersKeepTheirPlaces() {
        clock.set(Instant.parse("2026-12-10T07:30:00Z"));
        QueueService.Standing ahead = queue.join(eventId, "+263771000061", null,
                window(EventSalesWindowDTO.ON_SALE, 60));
        QueueService slow = queueOver(new QueueStore(redis) {
            @Override
            public Optional<Long> rank(UUID event, String entryHash) {
                throw new QueryTimeoutException("Redis command timed out");
            }
        });

        assertCode(() -> slow.join(eventId, "+263771000062", null, window(EventSalesWindowDTO.ON_SALE, 60)),
                QueueService.QUEUE_UNAVAILABLE);

        assertThat(redis.opsForZSet().zCard(QueueStore.lineKey(eventId))).isEqualTo(1);
        assertThat(queue.status(eventId, ahead.queueToken()).position()).isEqualTo(1);
        assertThat(queue.join(eventId, "+263771000062", null, window(EventSalesWindowDTO.ON_SALE, 60)).position())
                .isEqualTo(2);
    }

    /** The queue over a store whose answers the test controls. */
    private QueueService queueOver(QueueStore answers) {
        return new QueueService(answers, new SimpleMeterRegistry(), Duration.ofMinutes(10), Duration.ofDays(7),
                clock);
    }

    @Test
    void everyKeyTheQueueWrites_carriesATtl() {
        clock.set(Instant.parse("2026-12-10T07:30:00Z"));
        QueueService.Standing joined = queue.join(eventId, "+263771000050", null,
                window(EventSalesWindowDTO.ON_SALE, 60));
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 60));
        clock.plus(Duration.ofSeconds(2));
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 60));
        queue.status(eventId, joined.queueToken());
        Set<String> keys = redis.keys("bq:*");
        assertThat(keys).isNotEmpty();
        for (String key : keys) {
            assertThat(redis.getExpire(key)).as(key).isPositive();
        }
    }

    private static void assertCode(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ApiProblemException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    /** A clock the test moves. */
    static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void set(Instant instant) {
            now = instant;
        }

        void plus(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
