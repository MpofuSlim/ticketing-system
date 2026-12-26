package com.innbucks.bookingservice.queue;

import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.exception.ApiProblemException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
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
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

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
        redis.execute((RedisCallback<Void>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
        store = new QueueStore(redis);
        queue = queueOver(store);
    }

    /** The queue over a store whose answers the test controls. */
    private QueueService queueOver(QueueStore answers) {
        return queueOver(answers, 100_000, 150_000);
    }

    private QueueService queueOver(QueueStore answers, int maxWaiting, int maxPlaces) {
        return new QueueService(answers, new SimpleMeterRegistry(), new QueueProperties(Duration.ofMinutes(10),
                Duration.ofMinutes(30), Duration.ofHours(1), Duration.ofDays(7), maxWaiting, maxPlaces), clock);
    }

    private EventSalesWindowDTO window(String status, Integer rate) {
        return windowOf(eventId, status, rate);
    }

    private EventSalesWindowDTO windowOf(UUID event, String status, Integer rate) {
        return EventSalesWindowDTO.builder().eventId(event).status(status).salesStartDateTime(opens)
                .queueAdmitPerMinute(rate).build();
    }

    private QueueService.Standing join(String phone) {
        return queue.join(eventId, phone, null, window(EventSalesWindowDTO.NOT_YET_ON_SALE, 60));
    }

    private double admitted() {
        return Double.parseDouble(redis.opsForValue().get(QueueStore.admittedKey(eventId)));
    }

    private long inLine() {
        return redis.opsForZSet().zCard(QueueStore.lineKey(eventId));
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
        assertThat(admitted()).isZero();

        // 5 seconds at 60 a minute lets 5 through.
        clock.plus(Duration.ofSeconds(5));
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 60));
        assertThat(admitted()).isEqualTo(5.0);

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
        assertThat(admitted()).isLessThanOrEqualTo(2.0);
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
    void joiningAQueuelessOrClosedEvent_isRefused() {
        assertCode(() -> queue.join(eventId, "+263771000030", null, window(EventSalesWindowDTO.ON_SALE, null)),
                QueueService.NO_QUEUE);
        assertCode(() -> queue.join(eventId, "+263771000030", null, window(EventSalesWindowDTO.ENDED, 60)),
                QueueService.QUEUE_CLOSED);
    }

    @Test
    void fiftyJoinsOfOnePhoneAtOnce_takeOnePlace() throws Exception {
        onTheOpen();
        assertThat(joinedAtOnce(50, i -> queue.join(eventId, "+263771000040", null, onSale()))).isEqualTo(1);
        assertThat(inLine()).isEqualTo(1);
    }

    /** How many of so many joins, all at once, took a place. */
    private static int joinedAtOnce(int joins, IntFunction<QueueService.Standing> join) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < joins; i++) {
                int buyer = i;
                results.add(pool.submit((Callable<Boolean>) () -> {
                    start.await();
                    try {
                        join.apply(buyer);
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
            return joined;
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
                             Config config, Limits limits, Duration ttl) {
                super.join(event, joining, entryHash, preOpenScore, nowMillis, config, limits, ttl);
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
            public Optional<Place> place(UUID event, String entryHash) {
                throw new QueryTimeoutException("Redis command timed out");
            }
        });

        assertCode(() -> slow.join(eventId, "+263771000062", null, window(EventSalesWindowDTO.ON_SALE, 60)),
                QueueService.QUEUE_UNAVAILABLE);

        assertThat(inLine()).isEqualTo(1);
        assertThat(queue.status(eventId, ahead.queueToken()).position()).isEqualTo(1);
        assertThat(queue.join(eventId, "+263771000062", null, window(EventSalesWindowDTO.ON_SALE, 60)).position())
                .isEqualTo(2);
    }

    // ---- a queue has a size -------------------------------------------------------------------

    private void onTheOpen() {
        clock.set(Instant.parse("2026-12-10T07:00:00Z"));
    }

    private EventSalesWindowDTO onSale() {
        return window(EventSalesWindowDTO.ON_SALE, 1);
    }

    private static String phone(int buyer) {
        return "+26377%07d".formatted(buyer);
    }

    private QueueService.Standing join(QueueService queue, int buyer) {
        return queue.join(eventId, phone(buyer), null, onSale());
    }

    /** So many minutes of the sale, one buyer let through in each. */
    private void sellFor(QueueService queue, int minutes) {
        queue.advance(eventId, onSale());
        for (int i = 0; i < minutes; i++) {
            clock.plus(Duration.ofMinutes(1));
            queue.advance(eventId, onSale());
        }
    }

    @Test
    void aFullQueue_turnsNewBuyersAway_andNobodyWhoIsInIt() {
        onTheOpen();
        QueueService small = queueOver(store, 3, 10);
        QueueService.Standing first = join(small, 1);
        join(small, 2);
        join(small, 3);
        Set<String> keys = redis.keys("*");

        assertThatThrownBy(() -> join(small, 4)).isInstanceOfSatisfying(ApiProblemException.class, e -> {
            assertThat(e.getErrorCode()).isEqualTo(QueueService.QUEUE_FULL);
            assertThat(e.getExtra()).containsEntry("retryAfterSeconds", 60);
        });
        assertThat(redis.keys("*")).as("a join that found no room leaves nothing").isEqualTo(keys);
        assertThat(small.join(eventId, phone(1), first.queueToken(), onSale()).position()).isEqualTo(1);

        // One is let through, so there is room for one more to wait.
        sellFor(small, 1);
        assertThat(join(small, 4).position()).isEqualTo(3);
        assertCode(() -> join(small, 5), QueueService.QUEUE_FULL);
    }

    @Test
    void theQueuesOfEveryEvent_shareOneSize() {
        onTheOpen();
        QueueService small = queueOver(store, 5, 6);
        UUID other = UUID.randomUUID();
        for (int i = 1; i <= 4; i++) {
            small.join(other, phone(i), null, windowOf(other, EventSalesWindowDTO.ON_SALE, 1));
        }
        join(small, 1);
        join(small, 2);

        assertCode(() -> join(small, 3), QueueService.QUEUE_FULL);
        assertCode(() -> small.join(other, phone(5), null, windowOf(other, EventSalesWindowDTO.ON_SALE, 1)),
                QueueService.QUEUE_FULL);

        // The other event is over, and an hour later its places are free again.
        small.advance(other, windowOf(other, EventSalesWindowDTO.ENDED, 1));
        clock.plus(Duration.ofHours(1));
        small.advance(other, windowOf(other, EventSalesWindowDTO.ENDED, 1));
        assertThat(join(small, 3).position()).isEqualTo(3);
    }

    @Test
    void manyWhoJoinAtOnce_neverPassTheSize() throws Exception {
        onTheOpen();
        QueueService small = queueOver(store, 10, 10);
        assertThat(joinedAtOnce(50, i -> join(small, i))).isEqualTo(10);
        assertThat(inLine()).isEqualTo(10);
    }

    /** What the queue may take of the cell's one Redis: 256 MB, and every service's writes fail once it is full. */
    @Test
    void everyPlaceThereMayBe_takesLessThanHalfOfRedis() {
        int places = 5_000;
        long before = usedMemory();
        for (int i = 0; i < places; i++) {
            store.join(eventId, phone(i), QueueService.hash("token " + i), null, clock.millis(),
                    new QueueStore.Config(600, null), new QueueStore.Limits(places, places), Duration.ofDays(7));
        }
        long each = (usedMemory() - before) / places;

        int most = new Binder(new MapConfigurationPropertySource())
                .bindOrCreate("app.booking.queue", QueueProperties.class).maxPlaces();
        assertThat(each).isBetween(300L, 850L);
        assertThat(each * most).isLessThan((256L << 20) / 2);
    }

    private static long usedMemory() {
        return Long.parseLong(redis.execute((RedisCallback<String>) c ->
                c.serverCommands().info("memory").getProperty("used_memory")));
    }

    // ---- a turn does not last for ever -----------------------------------------------------------

    @Test
    void aTurnNobodyTook_makesRoomAfterHalfAnHour_andTheOthersKeepTheirPlaces() {
        onTheOpen();
        List<String> tokens = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            tokens.add(join(queue, i).queueToken());
        }
        // The first buyer's turn came 29 minutes ago.
        sellFor(queue, 30);
        assertCode(() -> join(queue, 1), QueueService.ALREADY_IN_QUEUE);
        assertThat(inLine()).isEqualTo(40);

        sellFor(queue, 1);
        assertCode(() -> queue.status(eventId, tokens.get(0)), QueueService.NOT_IN_QUEUE);
        assertThat(inLine()).isEqualTo(39);
        assertThat(queue.status(eventId, tokens.get(30)).status()).isEqualTo(QueueService.ADMITTED);
        assertThat(queue.status(eventId, tokens.get(31)).position()).isEqualTo(1);
        assertThat(queue.status(eventId, tokens.get(39)).position()).isEqualTo(9);
        // Their number is free, for a place at the back.
        assertThat(join(queue, 1).position()).isEqualTo(10);
    }

    @Test
    void aPlaceWhosePassIsStillGood_isKeptUntilTheNextRound() {
        onTheOpen();
        String late = join(queue, 1).queueToken();
        for (int i = 2; i <= 100; i++) {
            join(queue, i);
        }
        sellFor(queue, 30);
        String pass = queue.status(eventId, late).admissionPass();

        sellFor(queue, 5);
        assertThat(queue.status(eventId, late).admissionPass()).isEqualTo(pass);
        queue.requirePass(eventId, phone(1), pass);
        sellFor(queue, 5);
        assertThat(queue.status(eventId, late).status()).isEqualTo(QueueService.PASS_EXPIRED);
        sellFor(queue, 21);
        assertCode(() -> queue.status(eventId, late), QueueService.NOT_IN_QUEUE);
    }

    @Test
    void whileSalesArePaused_noTurnRunsOut() {
        onTheOpen();
        String first = join(queue, 1).queueToken();
        for (int i = 2; i <= 40; i++) {
            join(queue, i);
        }
        sellFor(queue, 1);
        for (int hour = 0; hour < 3; hour++) {
            clock.plus(Duration.ofHours(1));
            queue.advance(eventId, window(EventSalesWindowDTO.SALES_PAUSED, 1));
        }
        assertThat(admitted()).isEqualTo(1.0);

        sellFor(queue, 29);
        assertThat(queue.status(eventId, first).status()).isEqualTo(QueueService.ADMITTED);
    }

    @Test
    void aPassIsOnlyGivenToAPlaceThatIsThere() {
        assertThat(store.issuePass(eventId, QueueService.hash("gone"), phone(1), "pass", QueueService.hash("pass"),
                clock.millis() + 600_000, Duration.ofMinutes(10), Duration.ofDays(7))).isEmpty();
        assertThat(redis.keys("*")).isEmpty();
    }

    /** A buyer in a line that never lets go of anybody. */
    private static final class Buyer {
        private final String phone;
        private final String token;
        private final long place;
        /** When their turn came, or when sales were last paused after it. */
        private Instant turn;
        private Instant passEnds;
        private boolean mayBeGone;

        private Buyer(String phone, String token, long place) {
            this.phone = phone;
            this.token = token;
            this.place = place;
        }

        private boolean passIsGood(Instant now) {
            return passEnds != null && now.isBefore(passEnds);
        }
    }

    /**
     * Two and a half hours of a sale at random: buyers join, ask, stay away
     * and come back, and now and then sales are paused. Whoever still has a
     * place stands exactly where they would if nobody's were ever given up,
     * and a place is given up between half an hour and an hour after its turn.
     */
    @Test
    void whoeverMakesRoom_nobodyElseIsMoved() {
        Random random = new Random(20261226);
        // A few places a step, so that a round takes many steps.
        QueueService queue = queueOver(new QueueStore(redis) {
            @Override
            public Step giveUpPastTurns(UUID event, long nowMillis, Duration turnTtl, int skip, int batch,
                                        Duration ttl) {
                return super.giveUpPastTurns(event, nowMillis, turnTtl, skip, 7, ttl);
            }
        });
        onTheOpen();
        Instant end = clock.instant().plus(Duration.ofHours(5));
        List<Buyer> line = new ArrayList<>();
        long through = 0;
        int gone = 0;
        int cameBack = 0;
        queue.advance(eventId, window(EventSalesWindowDTO.ON_SALE, 6));
        while (clock.instant().isBefore(end)) {
            for (int i = random.nextInt(7); i > 0; i--) {
                line.add(joinAtTheBack(queue, phone(line.size()), line.size() - through + 1, line.size()));
            }
            // Six a minute: one in every ten seconds.
            int seconds = 10 * (1 + random.nextInt(6));
            clock.plus(Duration.ofSeconds(seconds));
            // About one pause an hour: a pause starts every turn afresh.
            boolean pause = random.nextInt(100) == 0;
            queue.advance(eventId, window(pause ? EventSalesWindowDTO.SALES_PAUSED : EventSalesWindowDTO.ON_SALE, 6));
            Instant now = clock.instant();
            if (pause) {
                line.subList(0, (int) through).forEach(b -> b.turn = now);
            } else {
                line.subList(0, (int) through).stream()
                        .filter(b -> !b.turn.plus(Duration.ofMinutes(30)).isAfter(now) && !b.passIsGood(now))
                        .forEach(b -> b.mayBeGone = true);
                long next = Math.min(line.size(), through + seconds / 10);
                line.subList((int) through, (int) next).forEach(b -> b.turn = now);
                through = next;
            }
            for (int i = 0; i < 8 && !line.isEmpty(); i++) {
                Buyer buyer = line.get(random.nextInt(line.size()));
                if (stillThere(queue, buyer, through, now)) {
                    continue;
                }
                gone++;
                if (random.nextBoolean() && store.entryOf(eventId, buyer.phone).isEmpty()) {
                    cameBack++;
                    line.add(joinAtTheBack(queue, buyer.phone, line.size() - through + 1, line.size()));
                }
            }
        }
        assertThat(gone).isGreaterThan(100);
        assertThat(cameBack).isGreaterThan(30);
        assertThat(inLine()).isLessThan(line.size() - 300L);
        assertThat(redis.keys("bq:{" + eventId + "}:entry:*")).hasSize((int) inLine());
        assertThat(redis.keys("bq:{" + eventId + "}:phone:*")).hasSize((int) inLine());
    }

    private Buyer joinAtTheBack(QueueService queue, String phone, long position, long place) {
        QueueService.Standing joined = queue.join(eventId, phone, null, window(EventSalesWindowDTO.ON_SALE, 6));
        assertThat(joined.position()).isEqualTo(position);
        return new Buyer(phone, joined.queueToken(), place);
    }

    /** Asks where the buyer stands and checks it; false when their place was given up, and rightly. */
    private boolean stillThere(QueueService queue, Buyer buyer, long through, Instant now) {
        QueueService.Standing standing;
        try {
            standing = queue.status(eventId, buyer.token);
        } catch (ApiProblemException e) {
            assertThat(e.getErrorCode()).isEqualTo(QueueService.NOT_IN_QUEUE);
            assertThat(buyer.mayBeGone).as("only a turn that has been over for half an hour is given up").isTrue();
            return false;
        }
        if (buyer.place >= through) {
            assertThat(standing.status()).isEqualTo(QueueService.WAITING);
            assertThat(standing.position()).isEqualTo(buyer.place - through + 1);
            return true;
        }
        // Two rounds, each up to one step late; and one more for a pass that was still good.
        Instant latest = buyer.turn.plus(Duration.ofMinutes(62));
        if (buyer.passEnds != null && buyer.passEnds.plus(Duration.ofMinutes(31)).isAfter(latest)) {
            latest = buyer.passEnds.plus(Duration.ofMinutes(31));
        }
        assertThat(now).as("a turn that is over makes room").isBeforeOrEqualTo(latest);
        if (buyer.passEnds == null) {
            buyer.passEnds = now.plus(Duration.ofMinutes(10));
        }
        assertThat(standing.status())
                .isEqualTo(buyer.passIsGood(now) ? QueueService.ADMITTED : QueueService.PASS_EXPIRED);
        return true;
    }

    // ---- nor does an event's queue ---------------------------------------------------------------

    @Test
    void anEventThatIsNotOnSaleAnyMore_keepsItsLineForAnHour_thenNothingOfItIsLeft() {
        onTheOpen();
        for (EventSalesWindowDTO over : List.of(window(EventSalesWindowDTO.ENDED, 1),
                window(EventSalesWindowDTO.SALES_CLOSED, 1), window(EventSalesWindowDTO.ON_SALE, null))) {
            // More than one step's.
            for (int i = 0; i < QueueService.BATCH + 100; i++) {
                store.join(eventId, phone(i), QueueService.hash("token " + i), null, clock.millis(),
                        new QueueStore.Config(1, null), new QueueStore.Limits(1000, 1000), Duration.ofDays(7));
            }
            sellFor(queue, 2);
            long waiting = inLine();

            queue.advance(eventId, over);
            clock.plus(Duration.ofMinutes(59));
            queue.advance(eventId, over);
            // Not answering says nothing about the event.
            queue.advance(eventId, null);
            assertThat(inLine()).isEqualTo(waiting);

            clock.plus(Duration.ofMinutes(1));
            queue.advance(eventId, over);
            assertThat(redis.keys("*")).as(over.getStatus()).isEmpty();
        }
    }

    @Test
    void aSaleThatIsOpenAgainWithinTheHour_goesOnWithTheSameLine() {
        onTheOpen();
        join(queue, 1);
        String second = join(queue, 2).queueToken();
        sellFor(queue, 1);
        for (int i = 0; i < 3; i++) {
            queue.advance(eventId, window(EventSalesWindowDTO.SALES_CLOSED, 1));
            clock.plus(Duration.ofMinutes(50));
            queue.advance(eventId, window(EventSalesWindowDTO.SALES_PAUSED, 1));
        }
        assertThat(queue.status(eventId, second).position()).isEqualTo(1);
    }

    @Test
    void aPlaceTakenLongBeforeTheOpen_isThereAtTheOpen() {
        EventSalesWindowDTO inAMonth = window(EventSalesWindowDTO.NOT_YET_ON_SALE, 60);
        inAMonth.setSalesStartDateTime(opens.plusDays(30));
        queue.join(eventId, phone(1), null, inAMonth);
        // A queue that is open now needs its keys for less long.
        UUID other = UUID.randomUUID();
        onTheOpen();
        queue.join(other, phone(1), null, windowOf(other, EventSalesWindowDTO.ON_SALE, 60));

        Set<String> keys = redis.keys("bq:{" + eventId + "}:*");
        keys.add(QueueStore.EVENTS_KEY);
        assertThat(keys).hasSizeGreaterThan(3).allSatisfy(key ->
                assertThat(redis.getExpire(key, TimeUnit.DAYS)).as(key).isGreaterThan(35));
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
        assertEveryKeyEnds();

        // Given up, put on hold and closed.
        join(queue, 51);
        join(queue, 52);
        sellFor(queue, 70);
        assertThat(inLine()).isLessThan(3);
        assertEveryKeyEnds();
        queue.advance(eventId, window(EventSalesWindowDTO.SALES_PAUSED, 1));
        queue.advance(eventId, window(EventSalesWindowDTO.SALES_CLOSED, 1));
        assertEveryKeyEnds();
    }

    private static void assertEveryKeyEnds() {
        assertThat(redis.keys("*")).isNotEmpty()
                .allSatisfy(key -> assertThat(redis.getExpire(key)).as(key).isPositive());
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
