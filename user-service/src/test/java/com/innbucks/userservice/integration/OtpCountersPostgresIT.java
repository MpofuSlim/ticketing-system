package com.innbucks.userservice.integration;

import com.innbucks.userservice.client.NotificationDeliveryException;
import com.innbucks.userservice.client.SmsNotificationClient;
import com.innbucks.userservice.client.WhatsAppNotificationClient;
import com.innbucks.userservice.entity.Otp;
import com.innbucks.userservice.repository.OtpRepository;
import com.innbucks.userservice.security.OtpHasher;
import com.innbucks.userservice.service.OtpService;
import com.innbucks.userservice.testsupport.PostgresIntegrationTestBase;
import com.innbucks.userservice.testsupport.TestPhones;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * SMS codes' counters against real Postgres, under real concurrency (2026-12-16
 * bot-abuse review, V61).
 *
 * <p>Before: a wrong guess was counted by reading the {@code otps} row, adding 1
 * in Java and saving it back, so concurrent guesses each read the same count; a
 * burst of ten left the code alive with a count of one or two, and the right
 * code still worked afterwards. The send quota was the same read-modify-write
 * of {@code otp_retry_attempts}, so ten requests at once each passed and each
 * sent an SMS (or collided on the unique key and failed). And nothing capped a
 * key's codes per day.
 *
 * <p>Then (same day, second pass): the 30-minute lockout was never stored (the
 * refusal was thrown inside the phase that wrote it, and rolled it back); a
 * right code deleted the key's counter, its day with it, so anyone who can read
 * their own codes reset the daily cap; and a burst of guesses was each tried
 * against the code before the first miss was counted, because only the sends
 * took the key's lock.
 *
 * <p>The guesses are watched through a trigger this test installs on
 * {@code otps}: it records every change to a row's {@code failed_attempts} and
 * every delete, in the order the row lock let them happen, so "exactly three
 * counted, in turn, and the third deletes the code" is read from the database
 * itself rather than inferred. How many guesses were compared with a live code
 * is counted by {@link ComparisonProbe}.
 *
 * <p>Threads are released together by a latch on a warmed connection pool, so
 * the requests overlap in the database.
 */
class OtpCountersPostgresIT extends PostgresIntegrationTestBase {

    private static final String RIGHT = "482913";
    private static final int THREADS = 10;
    /** The burst the key's lock bounds: more guesses than the pool runs at once. */
    private static final int BURST = 20;
    private static final int ROUNDS = 20;
    /** OtpService's key for a gate sign-in code; the row holds it exactly like this. */
    private static final String GATE_KEY_PREFIX = "gate-sign-in:";
    private static final String DAILY_CAP_REFUSED = "user.otp.daily_cap_refused";
    private static final Pattern TOO_MANY = Pattern.compile("Too many OTP requests\\. Try again in (\\d+) minute\\(s\\)\\.");

    @MockitoBean SmsNotificationClient sms;
    @MockitoBean WhatsAppNotificationClient whatsApp;
    @MockitoBean LoyaltyServiceClient loyalty;

    @Autowired OtpService otpService;
    @Autowired OtpRepository otps;
    @Autowired OtpHasher hasher;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired MeterRegistry meters;

    private ExecutorService threads;

    @BeforeEach
    void setUp() throws Exception {
        reset(sms, whatsApp, loyalty);
        threads = Executors.newFixedThreadPool(BURST + 2);
        recordCodeRowChanges();
        // Open the connections the races need before any race starts, so no
        // thread is late because its connection was still being made.
        race(BURST, i -> jdbc.queryForObject("SELECT 1 FROM pg_sleep(0.05)", Integer.class));
    }

    @AfterEach
    void tearDown() {
        ComparisonProbe.KEYS.clear();
        ComparisonProbe.COMPARED.set(0);
        if (threads != null) threads.shutdownNow();
        jdbc.execute("DROP TRIGGER IF EXISTS it_record_otp_row_change ON otps");
        jdbc.execute("DROP FUNCTION IF EXISTS it_record_otp_row_change()");
        jdbc.execute("DROP TABLE IF EXISTS it_otp_row_changes");
    }

    // ---- wrong guesses --------------------------------------------------------------

    @Test
    @DisplayName("ten wrong guesses at once: exactly three are counted, the third deletes the code, and the right code then fails")
    void tenConcurrentWrongGuesses_countExactlyThree() throws Exception {
        String phone = TestPhones.unique();
        String key = GATE_KEY_PREFIX + phone;
        plant(key);

        List<Boolean> answers = race(i -> otpService.verifyGateSignInCode(phone, wrong(i)));

        assertThat(answers).hasSize(THREADS).containsOnly(false);
        // One counted miss at a time, never two reading the same count, and the
        // transaction that counted the third deleting the code.
        assertThat(rowChanges(key)).containsExactly("UPDATE 1", "UPDATE 2", "UPDATE 3", "DELETE 3");
        assertThat(otpRow(key)).isNull();

        assertThat(otpService.verifyGateSignInCode(phone, RIGHT)).isFalse();
        assertThat(rowChanges(key)).hasSize(4);
    }

    @Test
    @DisplayName("the right code racing nine wrong ones passes only while fewer than three misses are counted, never after the third")
    void rightCodeRacingWrongOnes_neverPassesAfterTheThirdCountedMiss() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String key = TestPhones.unique();          // a password-reset code is keyed by the phone itself
            plant(key);
            int right = round % THREADS;

            List<Boolean> answers = race(i -> otpService.verifyPasswordResetOtp(key, i == right ? RIGHT : wrong(i)));

            for (int i = 0; i < THREADS; i++) {
                if (i != right) assertThat(answers.get(i)).as("a wrong guess, round %d", round).isFalse();
            }
            List<String> changes = rowChanges(key);
            if (answers.get(right)) {
                // Consumed after k < 3 counted misses: k counts in turn, then the
                // right code's delete, and nothing after it.
                long counted = changes.stream().filter(c -> c.startsWith("UPDATE")).count();
                assertThat(counted).as("misses counted before the right code passed, round %d: %s", round, changes)
                        .isLessThan(3);
                List<String> expected = new ArrayList<>();
                for (int k = 1; k <= counted; k++) expected.add("UPDATE " + k);
                expected.add("DELETE " + counted);
                assertThat(changes).as("round %d", round).containsExactlyElementsOf(expected);
            } else {
                // The third miss came first: it deleted the code, and the right
                // code found nothing to consume.
                assertThat(changes).as("round %d", round)
                        .containsExactly("UPDATE 1", "UPDATE 2", "UPDATE 3", "DELETE 3");
            }
            assertThat(otpRow(key)).isNull();
        }
    }

    @Test
    @DisplayName("twenty wrong guesses at once: the code is compared with at most three of them, then it is gone")
    void aBurstOfGuesses_isComparedWithTheCodeAtMostThreeTimes() throws Exception {
        String phone = TestPhones.unique();
        String key = GATE_KEY_PREFIX + phone;
        plant(key);
        ComparisonProbe.KEYS.add(key);

        List<Boolean> answers = race(BURST, i -> otpService.verifyGateSignInCode(phone, wrong(i)));

        assertThat(answers).hasSize(BURST).containsOnly(false);
        // Each guess queues on the key's lock and sees the misses committed before
        // it: three are compared with the code, the third's miss deletes it, and
        // the other seventeen find no code to be compared with.
        assertThat(ComparisonProbe.COMPARED.get()).as("guesses compared with the live code").isEqualTo(3);
        assertThat(rowChanges(key)).containsExactly("UPDATE 1", "UPDATE 2", "UPDATE 3", "DELETE 3");
        assertThat(otpRow(key)).isNull();
        assertThat(otpService.verifyGateSignInCode(phone, RIGHT)).isFalse();
    }

    @Test
    @DisplayName("a verify takes the sends' lock on its key first: it waits while another transaction holds it")
    void aVerify_waitsForTheKeysLock() throws Exception {
        String key = TestPhones.unique();               // a password-reset code, keyed by the phone itself
        plant(key);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> holder = threads.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
            jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                    (ResultSetExtractor<Void>) rs -> null, "otp-send:" + key);
            held.countDown();
            try {
                assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();

        Future<Boolean> verify = threads.submit(() -> otpService.verifyPasswordResetOtp(key, RIGHT));

        // The verify is queued on the key's lock, before it has read the code.
        assertThat(waitingForAnAdvisoryLock()).as("a verify waiting on the key's lock").isTrue();
        assertThat(verify).isNotDone();
        assertThat(otpRow(key)).as("the code, not yet read").isNotNull();

        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
        assertThat(verify.get(10, TimeUnit.SECONDS)).isTrue();
        assertThat(otpRow(key)).isNull();
    }

    // ---- the 30-minute lockout ---------------------------------------------------------

    @Test
    @DisplayName("the 4th code in 10 minutes stores a 30-minute lockout, and a request 11 minutes later is still refused")
    void theLockout_isStored_andStillRefuses11MinutesLater() {
        String phone = TestPhones.unique();
        String key = GATE_KEY_PREFIX + phone;
        AtomicInteger delivered = new AtomicInteger();
        doAnswer(inv -> {
            delivered.incrementAndGet();
            return null;
        }).when(sms).sendSms(eq(phone), anyString(), anyString());
        for (int i = 0; i < 3; i++) otpService.sendGateSignInCode(phone);

        assertThatThrownBy(() -> otpService.sendGateSignInCode(phone))
                .isInstanceOf(OtpService.OtpRateLimitException.class)
                .satisfies(refused -> assertThat(minutesToWait(refused)).isEqualTo(30));

        // Stored, not rolled back with the refusal: 30 minutes from the request
        // that tripped it, which came moments after the window's first.
        assertThat(retryRow(key)).containsEntry("attempt_count", 4).containsEntry("daily_send_count", 3);
        assertThat(lockoutSecondsAfterWindowStart(key)).isBetween(1800.0, 1860.0);

        // 11 minutes on: the 10-minute window is over, the lockout is not.
        shiftRetryRowBack(key, "11 minutes");
        assertThatThrownBy(() -> otpService.sendGateSignInCode(phone))
                .isInstanceOf(OtpService.OtpRateLimitException.class)
                .satisfies(refused -> assertThat(minutesToWait(refused)).isBetween(18L, 19L));
        assertThatThrownBy(() -> otpService.countGateSignInRequest(phone))
                .isInstanceOf(OtpService.OtpRateLimitException.class);
        assertThat(retryRow(key)).containsEntry("attempt_count", 4).containsEntry("daily_send_count", 3);
        assertThat(delivered).hasValue(3);

        // 31 minutes on: the lockout is over, and a new window starts.
        shiftRetryRowBack(key, "20 minutes");
        otpService.sendGateSignInCode(phone);
        assertThat(delivered).hasValue(4);
        assertThat(retryRow(key)).containsEntry("attempt_count", 1).containsEntry("daily_send_count", 4);
    }

    // ---- a right code keeps the day ------------------------------------------------------

    @Test
    @DisplayName("a right code starts the 10-minute count again but keeps the day: 20 codes used, the 21st is refused")
    void aRightCode_keepsTheDay_soTheDailyCapHolds() {
        String phone = TestPhones.unique();
        String key = GATE_KEY_PREFIX + phone;
        AtomicReference<String> lastMessage = new AtomicReference<>();
        doAnswer(inv -> {
            lastMessage.set(inv.getArgument(1));
            return null;
        }).when(sms).sendSms(eq(phone), anyString(), anyString());

        otpService.sendGateSignInCode(phone);
        Map<String, Object> firstDay = jdbc.queryForMap(
                "SELECT daily_window_starts_at FROM otp_retry_attempts WHERE phone_number = ?", key);
        assertThat(otpService.verifyGateSignInCode(phone, codeIn(lastMessage.get()))).isTrue();
        // The row stays: the window's count is back to 0, the day's is kept.
        assertThat(retryRow(key)).containsEntry("attempt_count", 0).containsEntry("daily_send_count", 1);
        assertThat(jdbc.queryForMap("SELECT daily_window_starts_at FROM otp_retry_attempts WHERE phone_number = ?", key))
                .isEqualTo(firstDay);

        for (int i = 2; i <= 20; i++) {
            otpService.sendGateSignInCode(phone);
            assertThat(otpService.verifyGateSignInCode(phone, codeIn(lastMessage.get()))).as("code %d", i).isTrue();
        }
        assertThat(retryRow(key)).containsEntry("attempt_count", 0).containsEntry("daily_send_count", 20);

        assertThatThrownBy(() -> otpService.sendGateSignInCode(phone))
                .isInstanceOf(OtpService.OtpRateLimitException.class)
                .satisfies(refused -> assertThat(minutesToWait(refused)).isBetween(1430L, 1440L));
    }

    // ---- the send quota ---------------------------------------------------------------

    @Test
    @DisplayName("ten code requests at once for one number: exactly the three the quota allows are sent, the fourth stores the lockout")
    void tenConcurrentSends_sendExactlyWhatTheQuotaAllows() throws Exception {
        String phone = TestPhones.unique();
        AtomicInteger delivered = new AtomicInteger();
        doAnswer(inv -> {
            delivered.incrementAndGet();
            return null;
        }).when(sms).sendSms(eq(phone), anyString(), anyString());

        List<String> outcomes = race(i -> {
            try {
                // The customer OTP: the same quota as every code, sent on this thread
                // (a reset's message leaves on the notification executor since
                // 2026-12-17, so it would be counted after the race).
                otpService.sendOtp(phone);
                return "sent";
            } catch (OtpService.OtpRateLimitException refused) {
                return "refused";
            }
        });

        // Any other failure (a duplicate key, a lost update) has already failed the race.
        assertThat(outcomes).filteredOn("sent"::equals).hasSize(3);
        assertThat(outcomes).filteredOn("refused"::equals).hasSize(THREADS - 3);
        assertThat(delivered).hasValue(3);
        // The fourth counted request tripped the 30-minute lockout and stored it;
        // the other six met that lockout and wrote nothing.
        assertThat(retryRow(phone)).containsEntry("attempt_count", 4).containsEntry("daily_send_count", 3);
        assertThat(lockoutSecondsAfterWindowStart(phone)).isBetween(1800.0, 1860.0);
        assertThat(otpRow(phone)).isNotNull();
    }

    // ---- the daily cap ----------------------------------------------------------------

    @Test
    @DisplayName("the daily cap: the 21st code in 24 hours is refused as the lockout refuses, and a code never delivered does not count")
    void dailyCap_refusesThe21stCode_andAnUndeliveredOneDoesNotCount() {
        String phone = TestPhones.unique();
        String key = GATE_KEY_PREFIX + phone;
        AtomicInteger delivered = new AtomicInteger();
        List<Boolean> sendLockFreeWhileSending = new ArrayList<>();
        Runnable deliveryWorks = () -> doAnswer(inv -> {
            delivered.incrementAndGet();
            sendLockFreeWhileSending.add(sendLockIsFree(key));
            return null;
        }).when(sms).sendSms(eq(phone), anyString(), anyString());
        deliveryWorks.run();
        double refusedBefore = dailyCapRefusals();

        for (int i = 0; i < 19; i++) {
            nextTenMinutes(key);
            otpService.sendGateSignInCode(phone);
        }
        assertThat(retryRow(key)).containsEntry("daily_send_count", 19);

        // Neither channel delivers: the send is put back, the day's count with it.
        doThrow(new NotificationDeliveryException("SMS gateway down"))
                .when(sms).sendSms(eq(phone), anyString(), anyString());
        doThrow(new NotificationDeliveryException("WhatsApp down"))
                .when(whatsApp).sendCustomNotification(eq(phone), anyString());
        nextTenMinutes(key);
        assertThatThrownBy(() -> otpService.sendGateSignInCode(phone)).isInstanceOf(NotificationDeliveryException.class);
        assertThat(retryRow(key)).containsEntry("daily_send_count", 19);

        // Delivered again: the day's 20th code goes out...
        reset(sms, whatsApp);
        deliveryWorks.run();
        nextTenMinutes(key);
        otpService.sendGateSignInCode(phone);
        assertThat(retryRow(key)).containsEntry("daily_send_count", 20);

        // ...and the 21st is refused with the lockout's exception and words, and
        // the wait until the day ends.
        nextTenMinutes(key);
        assertThatThrownBy(() -> otpService.sendGateSignInCode(phone))
                .isInstanceOf(OtpService.OtpRateLimitException.class)
                .satisfies(refused -> assertThat(minutesToWait(refused)).isBetween(1430L, 1440L));
        // A gate request for a number on no team spends the same allowance, so
        // it is refused alike: the answer still says nothing about the team.
        assertThatThrownBy(() -> otpService.countGateSignInRequest(phone))
                .isInstanceOf(OtpService.OtpRateLimitException.class)
                .satisfies(refused -> assertThat(minutesToWait(refused)).isBetween(1430L, 1440L));

        assertThat(delivered).hasValue(20);
        assertThat(retryRow(key)).containsEntry("daily_send_count", 20);
        assertThat(dailyCapRefusals() - refusedBefore).isEqualTo(2.0);
        // The per-key send lock is the issuing phase's: never held while a message leaves.
        assertThat(sendLockFreeWhileSending).hasSize(20).containsOnly(true);
    }

    // ---- helpers --------------------------------------------------------------------

    /**
     * Runs {@code task} on {@link #THREADS} threads released together and returns
     * their answers in thread order. A thread that throws fails the test.
     */
    private <T> List<T> race(IntFunction<T> task) throws Exception {
        return race(THREADS, task);
    }

    private <T> List<T> race(int count, IntFunction<T> task) throws Exception {
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int n = i;
            futures.add(threads.submit(() -> {
                ready.countDown();
                go.await();
                return task.apply(n);
            }));
        }
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        go.countDown();
        List<T> answers = new ArrayList<>();
        for (Future<T> future : futures) {
            answers.add(future.get(30, TimeUnit.SECONDS));
        }
        return answers;
    }

    private static String wrong(int i) {
        return String.format("%06d", (Integer.parseInt(RIGHT) + 1 + i) % 1_000_000);
    }

    /** A live code for {@code key} whose raw value is {@link #RIGHT}, with no misses counted. */
    private void plant(String key) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            otps.deleteByPhoneNumber(key);
            otps.save(Otp.builder().phoneNumber(key).code(hasher.hash(RIGHT))
                    .createdAt(Instant.now())
                    .expiresAt(Instant.now().plus(OtpService.OTP_TTL))
                    .build());
        });
    }

    /** Lets the 10-minute window pass for {@code key}, so only the daily cap can refuse its next code. */
    private void nextTenMinutes(String key) {
        jdbc.update("UPDATE otp_retry_attempts SET window_starts_at = window_starts_at - INTERVAL '11 minutes' "
                + "WHERE phone_number = ?", key);
    }

    /** Moves the key's quota row back in time, as if {@code interval} had passed. */
    private void shiftRetryRowBack(String key, String interval) {
        jdbc.update("UPDATE otp_retry_attempts SET window_starts_at = window_starts_at - CAST(? AS INTERVAL), "
                + "locked_until = locked_until - CAST(? AS INTERVAL), "
                + "daily_window_starts_at = daily_window_starts_at - CAST(? AS INTERVAL) "
                + "WHERE phone_number = ?", interval, interval, interval, key);
    }

    /** How long after the key's window started its lockout ends, in seconds; null when none is stored. */
    private Double lockoutSecondsAfterWindowStart(String key) {
        return jdbc.queryForObject("SELECT EXTRACT(EPOCH FROM locked_until - window_starts_at)::float8 "
                + "FROM otp_retry_attempts WHERE phone_number = ?", Double.class, key);
    }

    /** Polls pg_locks until some session waits for an advisory lock (5 seconds at most). */
    private boolean waitingForAnAdvisoryLock() throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Integer waiting = jdbc.queryForObject(
                    "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted", Integer.class);
            if (waiting != null && waiting > 0) return true;
            Thread.sleep(50);
        }
        return false;
    }

    private static String codeIn(String message) {
        Matcher m = Pattern.compile("code is (\\d{6})").matcher(message);
        assertThat(m.find()).as(message).isTrue();
        return m.group(1);
    }

    /** True when no transaction holds the key's send lock (asked from another connection). */
    private boolean sendLockIsFree(String key) {
        return CompletableFuture.supplyAsync(() -> jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtextextended(?, 0))", Boolean.class, "otp-send:" + key)).join();
    }

    private double dailyCapRefusals() {
        Counter counter = meters.find(DAILY_CAP_REFUSED).counter();
        assertThat(counter).as(DAILY_CAP_REFUSED + " is registered at start-up").isNotNull();
        return counter.count();
    }

    private static long minutesToWait(Throwable refusal) {
        Matcher m = TOO_MANY.matcher(refusal.getMessage());
        assertThat(m.matches()).as(refusal.getMessage()).isTrue();
        return Long.parseLong(m.group(1));
    }

    private Map<String, Object> otpRow(String key) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT code, failed_attempts FROM otps WHERE phone_number = ?", key);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> retryRow(String key) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT attempt_count, daily_send_count FROM otp_retry_attempts WHERE phone_number = ?", key);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * Records every change to an {@code otps} row's {@code failed_attempts}, and
     * every delete, in a table of its own. A row's changes queue on its row lock,
     * so the sequence is the order they took effect in.
     */
    private void recordCodeRowChanges() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS it_otp_row_changes (seq BIGSERIAL PRIMARY KEY, "
                + "phone_number VARCHAR(255) NOT NULL, change VARCHAR(6) NOT NULL, failed_attempts INTEGER NOT NULL)");
        jdbc.execute("""
                CREATE OR REPLACE FUNCTION it_record_otp_row_change() RETURNS trigger AS $$
                BEGIN
                    IF TG_OP = 'DELETE' THEN
                        INSERT INTO it_otp_row_changes (phone_number, change, failed_attempts)
                            VALUES (OLD.phone_number, 'DELETE', OLD.failed_attempts);
                        RETURN OLD;
                    END IF;
                    INSERT INTO it_otp_row_changes (phone_number, change, failed_attempts)
                        VALUES (NEW.phone_number, 'UPDATE', NEW.failed_attempts);
                    RETURN NEW;
                END
                $$ LANGUAGE plpgsql""");
        jdbc.execute("DROP TRIGGER IF EXISTS it_record_otp_row_change ON otps");
        jdbc.execute("CREATE TRIGGER it_record_otp_row_change AFTER UPDATE OF failed_attempts OR DELETE ON otps "
                + "FOR EACH ROW EXECUTE FUNCTION it_record_otp_row_change()");
    }

    /** {@code key}'s recorded changes, oldest first: "UPDATE n" (its count became n) or "DELETE n" (deleted at n). */
    private List<String> rowChanges(String key) {
        return jdbc.queryForList("SELECT change || ' ' || failed_attempts FROM it_otp_row_changes "
                + "WHERE phone_number = ? ORDER BY seq", String.class, key);
    }

    /**
     * Counts the guesses compared with a live code, for the keys a test puts in
     * {@link #KEYS}: it wraps the repository's {@code consume}, the one statement
     * that compares a guess with the stored code. Before each such call it asks,
     * on the caller's own connection and transaction, whether the key still has a
     * code with fewer than three misses: if so, this guess is about to be tried
     * against it. It then holds the guess for 25 ms after the comparison, before
     * its miss is counted: the moment where, before every verify took the key's
     * lock, a burst's guesses all overlapped.
     */
    @TestConfiguration
    static class ComparisonProbe {
        static final Set<String> KEYS = ConcurrentHashMap.newKeySet();
        static final AtomicInteger COMPARED = new AtomicInteger();

        @Bean
        static BeanPostProcessor otpRepositoryComparisonProbe(ObjectProvider<JdbcTemplate> jdbc) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (!(bean instanceof OtpRepository target)) return bean;
                    return Proxy.newProxyInstance(OtpRepository.class.getClassLoader(),
                            new Class<?>[] {OtpRepository.class}, (proxy, method, args) -> {
                                boolean probed = "consume".equals(method.getName()) && KEYS.contains((String) args[0]);
                                if (probed) {
                                    Integer live = jdbc.getObject().queryForObject("SELECT count(*) FROM otps "
                                            + "WHERE phone_number = ? AND failed_attempts < 3", Integer.class, args[0]);
                                    if (live != null && live > 0) COMPARED.incrementAndGet();
                                }
                                try {
                                    return method.invoke(target, args);
                                } catch (InvocationTargetException e) {
                                    throw e.getCause();
                                } finally {
                                    if (probed) Thread.sleep(25);
                                }
                            });
                }
            };
        }
    }
}
