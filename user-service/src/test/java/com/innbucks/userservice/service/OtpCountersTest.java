package com.innbucks.userservice.service;

import com.innbucks.userservice.client.EmailNotificationClient;
import com.innbucks.userservice.client.NotificationDeliveryException;
import com.innbucks.userservice.client.SmsNotificationClient;
import com.innbucks.userservice.client.WhatsAppNotificationClient;
import com.innbucks.userservice.entity.Otp;
import com.innbucks.userservice.entity.OtpRetryAttempt;
import com.innbucks.userservice.integration.LoyaltyServiceClient;
import com.innbucks.userservice.repository.CustomerProfileRepository;
import com.innbucks.userservice.repository.OtpRepository;
import com.innbucks.userservice.repository.OtpRetryAttemptRepository;
import com.innbucks.userservice.repository.PendingRegistrationRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.OtpHasher;
import com.innbucks.userservice.testsupport.RecordingTransactionManager;
import com.innbucks.userservice.testsupport.RecordingTransactionManager.Outcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The SMS-code counters, rule by rule (2026-12-16 bot-abuse review, V61): a
 * wrong guess is counted by one guarded statement, never read and saved back; a
 * key's send quota is read and written under its own advisory lock, which no
 * send ever holds; and a key gets at most {@code otp.daily-send-limit} codes in
 * the 24 hours from its first, refused exactly as the 10-minute lockout refuses.
 * The races themselves run against Postgres in {@code OtpCountersPostgresIT}.
 */
class OtpCountersTest {

    private static final String PHONE = "+263771234567";
    private static final OtpHasher HASHER = new OtpHasher("test-otp-hmac-secret-unit-tests-0123456789");

    private OtpRepository otps;
    private OtpRetryAttemptRepository retries;
    private SmsNotificationClient sms;
    private WhatsAppNotificationClient whatsApp;
    private EmailNotificationClient email;
    private OtpService service;
    /** What touched the database, in order: the lock and the counter reads. */
    private final List<String> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        otps = mock(OtpRepository.class);
        retries = mock(OtpRetryAttemptRepository.class);
        sms = mock(SmsNotificationClient.class);
        whatsApp = mock(WhatsAppNotificationClient.class);
        email = mock(EmailNotificationClient.class);
        when(retries.findByPhoneNumber(anyString())).thenAnswer(inv -> {
            events.add("read " + inv.getArgument(0));
            return Optional.empty();
        });
        service = new OtpService(otps, HASHER, retries, mock(UserRepository.class),
                mock(CustomerProfileRepository.class), mock(PendingRegistrationRepository.class),
                mock(LoyaltyServiceClient.class), whatsApp, sms, email);
    }

    /** Stands in for the real JdbcTemplate: records each lock taken and whether a transaction held it. */
    private final class RecordingJdbc extends JdbcTemplate {
        final List<String> locks = new ArrayList<>();
        final List<Boolean> inTransaction = new ArrayList<>();

        @Override
        public <T> T query(String sql, ResultSetExtractor<T> rse, Object... args) {
            assertThat(sql).isEqualTo(OtpKeyLock.LOCK_SQL);
            assertThat(args).hasSize(1);
            locks.add((String) args[0]);
            inTransaction.add(RecordingTransactionManager.inTransaction());
            events.add("lock " + args[0]);
            return null;
        }
    }

    private RecordingJdbc withTheLock() {
        RecordingJdbc jdbc = new RecordingJdbc();
        service.setKeyLock(new OtpKeyLock(jdbc));
        return jdbc;
    }

    private void counterIs(String key, OtpRetryAttempt attempt) {
        when(retries.findByPhoneNumber(key)).thenAnswer(inv -> {
            events.add("read " + key);
            return Optional.of(attempt);
        });
    }

    private static OtpRetryAttempt counter(String key, int sentInWindow, Instant windowStartsAt,
                                           int sentToday, Instant dayStartsAt) {
        return OtpRetryAttempt.builder().id(5L).phoneNumber(key)
                .attemptCount(sentInWindow).windowStartsAt(windowStartsAt)
                .dailySendCount(sentToday).dailyWindowStartsAt(dayStartsAt).build();
    }

    private static Instant ago(Duration d) {
        return Instant.now().minus(d);
    }

    // ---- a wrong guess is counted by one statement -----------------------------------

    @Test
    @DisplayName("a wrong guess is one guarded UPDATE: the row is never read, incremented in Java and saved back")
    void aWrongGuess_isCountedByOneStatement() {
        when(otps.countWrongGuess(eq(PHONE), any())).thenReturn(1);

        assertThat(service.verifyPasswordResetOtp(PHONE, "111111")).isFalse();

        InOrder order = inOrder(otps);
        order.verify(otps).consume(eq(PHONE), eq(HASHER.hash("111111")), any());
        order.verify(otps).countWrongGuess(eq(PHONE), any());
        order.verify(otps).deleteSpent(PHONE);
        verify(otps, never()).findByPhoneNumber(anyString());
        verify(otps, never()).save(any());
        verify(otps, never()).delete(any(Otp.class));
    }

    @Test
    @DisplayName("a guess that is not counted (no live code, or one already spent) deletes nothing")
    void anUncountedGuess_deletesNothing() {
        when(otps.countWrongGuess(eq(PHONE), any())).thenReturn(0);

        assertThat(service.verifyPasswordResetOtp(PHONE, "111111")).isFalse();

        verify(otps, never()).deleteSpent(anyString());
    }

    @Test
    @DisplayName("the right code counts no miss, starts the 10-minute count again and keeps the day's count")
    void theRightCode_countsNoMiss_andKeepsTheDay() {
        when(otps.consume(eq(PHONE), eq(HASHER.hash("482913")), any())).thenReturn(1);
        Instant before = Instant.now().minusSeconds(1);

        assertThat(service.verifyPasswordResetOtp(PHONE, "482913")).isTrue();

        verify(otps, never()).countWrongGuess(anyString(), any());
        verify(otps, never()).deleteSpent(anyString());
        // One statement that zeroes the window's count and ends a lockout; the
        // row (and with it the day) is never deleted, read or saved back.
        org.mockito.ArgumentCaptor<Instant> restartedAt = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(retries).restartShortWindow(eq(PHONE), restartedAt.capture());
        assertThat(restartedAt.getValue()).isAfter(before);
        verify(retries, never()).delete(any(OtpRetryAttempt.class));
        verify(retries, never()).findByPhoneNumber(anyString());
        verify(retries, never()).save(any());
    }

    @Test
    @DisplayName("the statement that restarts the window after a right code leaves the day's columns alone")
    void theRestartStatement_leavesTheDayAlone() throws NoSuchMethodException {
        String restart = OtpRetryAttemptRepository.class.getMethod("restartShortWindow", String.class, Instant.class)
                .getAnnotation(Query.class).value();

        assertThat(restart)
                .startsWith("update OtpRetryAttempt a set a.attemptCount = 0, a.windowStartsAt = :now, a.lockedUntil = null")
                .endsWith("where a.phoneNumber = :key")
                .doesNotContain("daily");
    }

    @Test
    @DisplayName("every verify counts its miss against its own key, exactly as the code is stored")
    void everyVerifyPath_countsAgainstItsOwnKey() {
        assertThat(service.verifyOtp("0771234567", "111111")).isFalse();
        assertThat(service.verifyPasswordResetOtp("tariro@example.com", "111111")).isFalse();
        assertThat(service.verifyBusinessRegistrationCode(PHONE, "111111")).isFalse();
        assertThat(service.verifyGateSignInCode(PHONE, "111111")).isFalse();
        assertThat(service.verifySalesAgentInviteCode(PHONE, "111111")).isFalse();
        // A blank code is refused before anything is looked at, as before: it counts nothing.
        assertThat(service.verifyGateSignInCode(PHONE, " ")).isFalse();

        verify(otps).countWrongGuess(eq(PHONE), any());                 // the customer OTP, canonicalised
        verify(otps).countWrongGuess(eq("tariro@example.com"), any());
        verify(otps).countWrongGuess(eq("business-registration:" + PHONE), any());
        verify(otps).countWrongGuess(eq("gate-sign-in:" + PHONE), any());   // once: the blank code added none
        verify(otps).countWrongGuess(eq("sales-agent-invite:" + PHONE), any());
    }

    @Test
    @DisplayName("the statements carry the guards: only a live, unspent code is consumed or counted, and a spent one is deleted")
    void theRepositoryStatementsCarryTheGuards() throws NoSuchMethodException {
        assertThat(Otp.MAX_FAILED_VERIFICATIONS).isEqualTo(3).isEqualTo(OtpService.MAX_FAILED_VERIFICATIONS);
        assertThat(query("consume", String.class, String.class, Instant.class))
                .startsWith("delete from Otp o where o.phoneNumber = :phone")
                .contains("o.code = :code", "o.expiresAt > :now", "o.failedAttempts < 3");
        assertThat(query("countWrongGuess", String.class, Instant.class))
                .startsWith("update Otp o set o.failedAttempts = o.failedAttempts + 1 where o.phoneNumber = :phone")
                .contains("o.expiresAt > :now", "o.failedAttempts < 3");
        assertThat(query("deleteSpent", String.class))
                .startsWith("delete from Otp o where o.phoneNumber = :phone")
                .contains("o.failedAttempts >= 3");
    }

    private static String query(String method, Class<?>... parameters) throws NoSuchMethodException {
        return OtpRepository.class.getMethod(method, parameters).getAnnotation(Query.class).value();
    }

    // ---- the send lock ----------------------------------------------------------------

    @Test
    @DisplayName("a send takes the key's lock first, inside its transaction, and the message leaves after the commit")
    void aSend_takesTheLockFirst_insideItsTransaction() {
        RecordingTransactionManager tm = new RecordingTransactionManager();
        service.setTransactionManager(tm);
        RecordingJdbc jdbc = withTheLock();
        List<Boolean> smsInTransaction = new ArrayList<>();
        doAnswer(inv -> smsInTransaction.add(RecordingTransactionManager.inTransaction()))
                .when(sms).sendSms(anyString(), anyString(), anyString());

        service.sendOtp("0771234567");

        assertThat(events).first().isEqualTo("lock otp-send:" + PHONE);
        assertThat(events).contains("read " + PHONE);
        assertThat(jdbc.inTransaction).containsExactly(true);
        assertThat(smsInTransaction).containsExactly(false);
        assertThat(tm.outcomes()).containsExactly(Outcome.COMMITTED);
    }

    @Test
    @DisplayName("each family's lock is its own key, namespaced: the code's key exactly as stored")
    void theLockKey_isTheCodesKey_namespaced() {
        service.setTransactionManager(new RecordingTransactionManager());
        RecordingJdbc jdbc = withTheLock();

        service.sendPasswordResetOtpToPhone(PHONE);
        service.sendPasswordResetOtpToEmail("tariro@example.com");
        service.sendBusinessRegistrationCode(PHONE);
        service.sendGateSignInCode(PHONE);
        service.sendSalesAgentInviteCode(PHONE);
        service.countGateSignInRequest(PHONE);

        assertThat(jdbc.locks).containsExactly(
                "otp-send:" + PHONE,
                "otp-send:tariro@example.com",
                "otp-send:business-registration:" + PHONE,
                "otp-send:gate-sign-in:" + PHONE,
                "otp-send:sales-agent-invite:" + PHONE,
                "otp-send:gate-sign-in:" + PHONE);
        assertThat(jdbc.inTransaction).containsOnly(true);
    }

    @Test
    @DisplayName("a gate request for a number on no team takes the same lock before it reads the counter")
    void aGateCount_takesTheLockBeforeItReads() {
        service.setTransactionManager(new RecordingTransactionManager());
        withTheLock();

        service.countGateSignInRequest(PHONE);

        // The lock, then the counter as it was (kept, to put back on a ceiling refusal), then the quota check.
        assertThat(events).containsExactly("lock otp-send:gate-sign-in:" + PHONE,
                "read gate-sign-in:" + PHONE, "read gate-sign-in:" + PHONE);
    }

    @Test
    @DisplayName("every verify takes its key's lock first, inside its transaction, before the code is read")
    void everyVerify_takesTheKeysLockFirst() {
        RecordingTransactionManager tm = new RecordingTransactionManager();
        service.setTransactionManager(tm);
        RecordingJdbc jdbc = withTheLock();
        when(otps.consume(anyString(), anyString(), any())).thenAnswer(inv -> {
            events.add("consume " + inv.getArgument(0));
            return 0;
        });
        when(otps.countWrongGuess(anyString(), any())).thenAnswer(inv -> {
            events.add("count " + inv.getArgument(0));
            return 1;
        });

        assertThat(service.verifyOtp("0771234567", "111111")).isFalse();
        assertThat(service.verifyPasswordResetOtp("tariro@example.com", "111111")).isFalse();
        assertThat(service.verifyBusinessRegistrationCode(PHONE, "111111")).isFalse();
        assertThat(service.verifyGateSignInCode(PHONE, "111111")).isFalse();
        assertThat(service.verifySalesAgentInviteCode(PHONE, "111111")).isFalse();

        List<String> expected = new ArrayList<>();
        for (String key : List.of(PHONE, "tariro@example.com", "business-registration:" + PHONE,
                "gate-sign-in:" + PHONE, "sales-agent-invite:" + PHONE)) {
            expected.addAll(List.of("lock otp-send:" + key, "consume " + key, "count " + key));
        }
        assertThat(events).containsExactlyElementsOf(expected);
        assertThat(jdbc.inTransaction).hasSize(5).containsOnly(true);
        assertThat(tm.outcomes()).hasSize(5).containsOnly(Outcome.COMMITTED);
    }

    @Test
    @DisplayName("a right code is consumed and the window restarted under the key's lock")
    void aRightCode_isConsumedUnderTheLock() {
        service.setTransactionManager(new RecordingTransactionManager());
        withTheLock();
        when(otps.consume(eq("gate-sign-in:" + PHONE), eq(HASHER.hash("482913")), any())).thenAnswer(inv -> {
            events.add("consume");
            return 1;
        });
        when(retries.restartShortWindow(eq("gate-sign-in:" + PHONE), any())).thenAnswer(inv -> {
            events.add("restart window");
            return 1;
        });

        assertThat(service.verifyGateSignInCode(PHONE, "482913")).isTrue();

        assertThat(events).containsExactly("lock otp-send:gate-sign-in:" + PHONE, "consume", "restart window");
    }

    @Test
    @DisplayName("support's reset code is written under the address's lock, in the caller's transaction")
    void theSupportResetCode_isWrittenUnderTheLock() {
        RecordingTransactionManager tm = new RecordingTransactionManager();
        service.setTransactionManager(tm);
        RecordingJdbc jdbc = withTheLock();
        when(otps.deleteByPhoneNumber("tariro@example.com")).thenAnswer(inv -> {
            events.add("replace code");
            return 1;
        });

        new org.springframework.transaction.support.TransactionTemplate(tm).executeWithoutResult(status ->
                service.sendPasswordResetOtpToEmailAfterCommit("tariro@example.com", delivered -> { }));

        assertThat(events).containsExactly("lock otp-send:tariro@example.com", "replace code");
        assertThat(jdbc.inTransaction).containsExactly(true);
        verify(otps).save(any(Otp.class));
    }

    @Test
    @DisplayName("a failed delivery is put back under the same lock, in a transaction of its own")
    void theRevert_takesTheLockToo() {
        RecordingTransactionManager tm = new RecordingTransactionManager();
        service.setTransactionManager(tm);
        RecordingJdbc jdbc = withTheLock();
        doThrow(new NotificationDeliveryException("SMS gateway down")).when(sms).sendSms(anyString(), anyString(), anyString());
        doThrow(new NotificationDeliveryException("WhatsApp down")).when(whatsApp).sendCustomNotification(anyString(), anyString());

        assertThatThrownBy(() -> service.sendOtp(PHONE)).isInstanceOf(NotificationDeliveryException.class);

        assertThat(jdbc.locks).containsExactly("otp-send:" + PHONE, "otp-send:" + PHONE);
        assertThat(jdbc.inTransaction).containsExactly(true, true);
        assertThat(tm.outcomes()).containsExactly(Outcome.COMMITTED, Outcome.COMMITTED);
    }

    @Test
    @DisplayName("the lock is never taken outside a transaction: an _xact_ lock would be released at once")
    void theLock_isRefusedOutsideATransaction() {
        withTheLock();   // and no transaction manager

        assertThatThrownBy(() -> service.sendOtp(PHONE)).isInstanceOf(IllegalStateException.class);

        assertThat(events).isEmpty();
        verifyNoInteractions(sms, whatsApp);
        verify(retries, never()).save(any());
    }

    // ---- the daily cap ----------------------------------------------------------------

    @Test
    @DisplayName("the first code counted starts the day")
    void theFirstCode_startsTheDay() {
        List<OtpRetryAttempt> saved = new ArrayList<>();
        when(retries.save(any(OtpRetryAttempt.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });

        service.sendGateSignInCode(PHONE);

        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getDailySendCount()).isEqualTo(1);
        assertThat(saved.get(0).getDailyWindowStartsAt()).isNotNull().isEqualTo(saved.get(0).getWindowStartsAt());
    }

    @Test
    @DisplayName("a row from before V61 (no day yet) starts its day at its next code")
    void aRowFromBeforeV59_startsItsDayAtTheNextCode() {
        Instant before = Instant.now().minusSeconds(1);
        OtpRetryAttempt attempt = counter(PHONE, 1, ago(Duration.ofMinutes(1)), 0, null);
        counterIs(PHONE, attempt);

        service.sendOtp(PHONE);

        assertThat(attempt.getAttemptCount()).isEqualTo(2);
        assertThat(attempt.getDailySendCount()).isEqualTo(1);
        assertThat(attempt.getDailyWindowStartsAt()).isAfter(before);
    }

    @Test
    @DisplayName("each code counted adds one to the day, whatever the 10-minute window does, and keeps the day's start")
    void eachCode_addsOneToTheDay() {
        Instant dayStart = ago(Duration.ofHours(2));
        OtpRetryAttempt attempt = counter(PHONE, 3, ago(Duration.ofMinutes(15)), 7, dayStart);
        counterIs(PHONE, attempt);

        service.sendOtp(PHONE);

        assertThat(attempt.getAttemptCount()).isEqualTo(1);           // the 10-minute window started again
        assertThat(attempt.getDailySendCount()).isEqualTo(8);
        assertThat(attempt.getDailyWindowStartsAt()).isEqualTo(dayStart);
    }

    @Test
    @DisplayName("past the cap: the lockout's exception and words, the wait until the day ends, nothing written or sent")
    void pastTheCap_isRefusedLikeTheLockout() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        service.setMeterRegistry(meters);
        Instant dayStart = ago(Duration.ofHours(1)).plusSeconds(30);   // 23 hours and 30 seconds left
        OtpRetryAttempt attempt = counter(PHONE, 0, ago(Duration.ofMinutes(1)), 20, dayStart);
        counterIs(PHONE, attempt);

        assertThatThrownBy(() -> service.sendOtp(PHONE))
                .isExactlyInstanceOf(OtpService.OtpRateLimitException.class)
                .hasMessage("Too many OTP requests. Try again in 1380 minute(s).");

        assertThat(attempt.getAttemptCount()).isZero();
        assertThat(attempt.getDailySendCount()).isEqualTo(20);
        assertThat(attempt.getDailyWindowStartsAt()).isEqualTo(dayStart);
        verify(retries, never()).save(any());
        verify(otps, never()).deleteByPhoneNumber(anyString());
        verify(otps, never()).save(any());
        verifyNoInteractions(sms, whatsApp);
        assertThat(meters.counter(OtpService.DAILY_CAP_REFUSED_METRIC).count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("in the day's last minute the wait reads one minute, as the lockout's does")
    void theLastMinute_readsOneMinute() {
        counterIs(PHONE, counter(PHONE, 0, ago(Duration.ofMinutes(1)), 20,
                ago(OtpService.DAILY_WINDOW).plusSeconds(20)));

        assertThatThrownBy(() -> service.sendOtp(PHONE))
                .isExactlyInstanceOf(OtpService.OtpRateLimitException.class)
                .hasMessage("Too many OTP requests. Try again in 1 minute(s).");
    }

    @Test
    @DisplayName("24 hours after its first code the day is over: the next code starts a new one")
    void anEndedDay_startsANewOne() {
        Instant before = Instant.now().minusSeconds(1);
        OtpRetryAttempt attempt = counter(PHONE, 0, ago(Duration.ofMinutes(1)), 20,
                ago(OtpService.DAILY_WINDOW).minusSeconds(1));
        counterIs(PHONE, attempt);

        service.sendOtp(PHONE);

        assertThat(attempt.getDailySendCount()).isEqualTo(1);
        assertThat(attempt.getDailyWindowStartsAt()).isAfter(before);
        verify(sms).sendSms(eq(PHONE), anyString(), anyString());
    }

    @Test
    @DisplayName("the default cap is 20: the 20th code of the day goes out, the 21st does not")
    void theDefaultCap_isTwenty() {
        Instant dayStart = ago(Duration.ofHours(3));
        OtpRetryAttempt attempt = counter(PHONE, 0, ago(Duration.ofMinutes(1)), 19, dayStart);
        counterIs(PHONE, attempt);

        service.sendOtp(PHONE);
        assertThat(attempt.getDailySendCount()).isEqualTo(20);

        attempt.setAttemptCount(0);    // the 10-minute window is not what refuses next
        assertThatThrownBy(() -> service.sendOtp(PHONE)).isExactlyInstanceOf(OtpService.OtpRateLimitException.class);
        verify(sms).sendSms(eq(PHONE), anyString(), anyString());
    }

    @Test
    @DisplayName("a limit of 0 or less is no daily cap")
    void noCap_atZeroOrLess() {
        for (int limit : new int[] {0, -1}) {
            ReflectionTestUtils.setField(service, "dailySendLimit", limit);
            OtpRetryAttempt attempt = counter(PHONE, 0, ago(Duration.ofMinutes(1)), 500, ago(Duration.ofHours(1)));
            counterIs(PHONE, attempt);

            service.sendOtp(PHONE);

            assertThat(attempt.getDailySendCount()).isEqualTo(501);
        }
    }

    @Test
    @DisplayName("at the cap AND in a lockout, the refusal gives the day's wait: the true one")
    void theCap_comesBeforeTheLockout() {
        OtpRetryAttempt attempt = counter(PHONE, 4, ago(Duration.ofMinutes(5)), 20,
                ago(Duration.ofHours(1)).plusSeconds(30));
        attempt.setLockedUntil(Instant.now().plus(Duration.ofMinutes(20)));
        counterIs(PHONE, attempt);

        assertThatThrownBy(() -> service.sendOtp(PHONE))
                .hasMessage("Too many OTP requests. Try again in 1380 minute(s).");
    }

    @Test
    @DisplayName("the 4th code in 10 minutes: the 30-minute lockout is written, its phase COMMITS, and only then is the request refused")
    void theLockout_isStored_thenRefused() {
        RecordingTransactionManager tm = new RecordingTransactionManager();
        service.setTransactionManager(tm);
        Instant windowStart = ago(Duration.ofMinutes(2));
        OtpRetryAttempt attempt = counter(PHONE, 3, windowStart, 3, ago(Duration.ofMinutes(2)));
        counterIs(PHONE, attempt);
        List<String> saved = new ArrayList<>();
        when(retries.save(any(OtpRetryAttempt.class))).thenAnswer(inv -> {
            OtpRetryAttempt row = inv.getArgument(0);
            saved.add("count=" + row.getAttemptCount() + " locked=" + (row.getLockedUntil() != null)
                    + " inTransaction=" + RecordingTransactionManager.inTransaction());
            return row;
        });
        Instant before = Instant.now().minusMillis(1);   // the service truncates its clock to microseconds

        assertThatThrownBy(() -> service.sendOtp(PHONE))
                .isExactlyInstanceOf(OtpService.OtpRateLimitException.class)
                .hasMessage("Too many OTP requests. Try again in 30 minute(s).");

        assertThat(saved).containsExactly("count=4 locked=true inTransaction=true");
        assertThat(attempt.getLockedUntil()).isBetween(before.plus(OtpService.LOCKOUT_DURATION),
                Instant.now().plus(OtpService.LOCKOUT_DURATION));
        // Thrown inside the phase, the refusal rolled the lockout back with it.
        assertThat(tm.outcomes()).containsExactly(Outcome.COMMITTED);
        assertThat(attempt.getDailySendCount()).isEqualTo(3);     // a lockout is not a code sent
        verify(otps, never()).save(any());
        verifyNoInteractions(sms, whatsApp);
    }

    @Test
    @DisplayName("the gate count trips and stores the lockout the same way, refused after its phase commits")
    void theGateCount_storesTheLockoutToo() {
        RecordingTransactionManager tm = new RecordingTransactionManager();
        service.setTransactionManager(tm);
        String key = "gate-sign-in:" + PHONE;
        OtpRetryAttempt attempt = counter(key, 3, ago(Duration.ofMinutes(2)), 3, ago(Duration.ofMinutes(2)));
        counterIs(key, attempt);

        assertThatThrownBy(() -> service.countGateSignInRequest(PHONE))
                .isExactlyInstanceOf(OtpService.OtpRateLimitException.class)
                .hasMessage("Too many OTP requests. Try again in 30 minute(s).");

        assertThat(attempt.getLockedUntil()).isNotNull();
        verify(retries).save(attempt);
        assertThat(tm.outcomes()).containsExactly(Outcome.COMMITTED);
    }

    @Test
    @DisplayName("a refusal while the lockout lasts writes nothing, and its phase commits too")
    void aRefusalInTheLockout_writesNothing() {
        RecordingTransactionManager tm = new RecordingTransactionManager();
        service.setTransactionManager(tm);
        OtpRetryAttempt attempt = counter(PHONE, 4, ago(Duration.ofMinutes(11)), 3, ago(Duration.ofMinutes(11)));
        attempt.setLockedUntil(Instant.now().plus(Duration.ofMinutes(19)).plusSeconds(30));
        counterIs(PHONE, attempt);

        assertThatThrownBy(() -> service.sendOtp(PHONE))
                .hasMessage("Too many OTP requests. Try again in 19 minute(s).");

        verify(retries, never()).save(any());
        verify(otps, never()).save(any());
        assertThat(tm.outcomes()).containsExactly(Outcome.COMMITTED);
        verifyNoInteractions(sms, whatsApp);
    }

    @Test
    @DisplayName("the 10-minute lockout refusing a request does not count it against the day")
    void aLockoutRefusal_isNotCountedAgainstTheDay() {
        OtpRetryAttempt attempt = counter(PHONE, 3, ago(Duration.ofMinutes(1)), 5, ago(Duration.ofHours(1)));
        counterIs(PHONE, attempt);

        assertThatThrownBy(() -> service.sendOtp(PHONE))
                .hasMessage("Too many OTP requests. Try again in 30 minute(s).");

        assertThat(attempt.getDailySendCount()).isEqualTo(5);
    }

    @Test
    @DisplayName("a gate request for a number on no team spends the day like a send, and is refused alike at the cap")
    void aGateCount_spendsTheDay() {
        String key = "gate-sign-in:" + PHONE;
        OtpRetryAttempt attempt = counter(key, 0, ago(Duration.ofMinutes(1)), 19, ago(Duration.ofHours(1)));
        counterIs(key, attempt);

        service.countGateSignInRequest(PHONE);
        assertThat(attempt.getDailySendCount()).isEqualTo(20);

        attempt.setAttemptCount(0);
        assertThatThrownBy(() -> service.countGateSignInRequest(PHONE))
                .isExactlyInstanceOf(OtpService.OtpRateLimitException.class)
                .hasMessageStartingWith("Too many OTP requests. Try again in ");
        verifyNoInteractions(sms, whatsApp);
    }

    @Test
    @DisplayName("a code that is never delivered is put back, the day's count and start with it")
    void aFailedDelivery_putsTheDayBack() {
        service.setTransactionManager(new RecordingTransactionManager());
        Instant dayStart = ago(Duration.ofHours(4));
        Instant windowStart = ago(Duration.ofMinutes(2));
        OtpRetryAttempt attempt = counter(PHONE, 1, windowStart, 5, dayStart);
        counterIs(PHONE, attempt);
        doThrow(new NotificationDeliveryException("SMS gateway down")).when(sms).sendSms(anyString(), anyString(), anyString());
        doThrow(new NotificationDeliveryException("WhatsApp down")).when(whatsApp).sendCustomNotification(anyString(), anyString());

        assertThatThrownBy(() -> service.sendOtp(PHONE)).isInstanceOf(NotificationDeliveryException.class);

        assertThat(attempt.getAttemptCount()).isEqualTo(1);
        assertThat(attempt.getWindowStartsAt()).isEqualTo(windowStart);
        assertThat(attempt.getDailySendCount()).isEqualTo(5);
        assertThat(attempt.getDailyWindowStartsAt()).isEqualTo(dayStart);
    }

    @Test
    @DisplayName("a never-delivered code that would have started a new day leaves the old day as it was")
    void aFailedFirstCodeOfTheDay_leavesTheOldDay() {
        service.setTransactionManager(new RecordingTransactionManager());
        Instant oldDay = ago(OtpService.DAILY_WINDOW.plusHours(1));
        Instant windowStart = ago(Duration.ofHours(2));
        OtpRetryAttempt attempt = counter(PHONE, 2, windowStart, 20, oldDay);
        counterIs(PHONE, attempt);
        doThrow(new NotificationDeliveryException("SMS gateway down")).when(sms).sendSms(anyString(), anyString(), anyString());
        doThrow(new NotificationDeliveryException("WhatsApp down")).when(whatsApp).sendCustomNotification(anyString(), anyString());

        assertThatThrownBy(() -> service.sendOtp(PHONE)).isInstanceOf(NotificationDeliveryException.class);

        assertThat(attempt.getDailySendCount()).isEqualTo(20);
        assertThat(attempt.getDailyWindowStartsAt()).isEqualTo(oldDay);
        assertThat(attempt.getAttemptCount()).isEqualTo(2);
        assertThat(attempt.getWindowStartsAt()).isEqualTo(windowStart);
    }

    @Test
    @DisplayName("the refusal metric is registered at zero, so its first increase is visible")
    void theMetric_isRegisteredAtZero() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        service.setMeterRegistry(meters);

        assertThat(meters.find(OtpService.DAILY_CAP_REFUSED_METRIC).counter()).isNotNull()
                .satisfies(c -> assertThat(c.count()).isZero());
    }
}
