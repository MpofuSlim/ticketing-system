package com.innbucks.userservice.service;

import com.innbucks.userservice.repository.OtpRetryAttemptRepository;
import com.innbucks.userservice.testsupport.RecordingTransactionManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link OtpKeyLock}: the one lock every writer of an SMS code's rows takes,
 * in one order when it takes several, and only ever inside a transaction.
 */
class OtpKeyLockTest {

    /** Records each lock statement instead of running it. */
    private static final class RecordingJdbc extends JdbcTemplate {
        final List<String> locked = new ArrayList<>();

        @Override
        public <T> T query(String sql, ResultSetExtractor<T> rse, Object... args) {
            assertThat(sql).isEqualTo("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))");
            locked.add((String) args[0]);
            return null;
        }
    }

    private final RecordingJdbc jdbc = new RecordingJdbc();
    private final OtpKeyLock lock = new OtpKeyLock(jdbc);

    private void inATransaction(Runnable work) {
        new TransactionTemplate(new RecordingTransactionManager()).executeWithoutResult(status -> work.run());
    }

    @Test
    @DisplayName("one key: a transaction-scoped advisory lock on the namespaced key")
    void oneKey() {
        inATransaction(() -> lock.lock("gate-sign-in:+263771234567"));

        assertThat(jdbc.locked).containsExactly("otp-send:gate-sign-in:+263771234567");
    }

    @Test
    @DisplayName("several keys: always in sorted order, blanks and repeats skipped")
    void severalKeys_inOneOrder() {
        inATransaction(() -> {
            lock.lockAll("tariro@example.com", "+263771234567");
            lock.lockAll("+263771234567", null, " ", "tariro@example.com", "+263771234567");
        });

        assertThat(jdbc.locked).containsExactly(
                "otp-send:+263771234567", "otp-send:tariro@example.com",
                "otp-send:+263771234567", "otp-send:tariro@example.com");
    }

    @Test
    @DisplayName("never outside a transaction: an _xact_ lock would be released at once")
    void refusedOutsideATransaction() {
        assertThatThrownBy(() -> lock.lock("+263771234567")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> lock.lockAll("+263771234567")).isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.locked).isEmpty();
    }

    @Test
    @DisplayName("the purge tries the same lock, on the same text, and re-checks the idle predicate on the row it deletes")
    void thePurge_triesTheSameLock() throws NoSuchMethodException {
        String purge = OtpRetryAttemptRepository.class
                .getMethod("purgeIdle", Instant.class, Instant.class, Instant.class, int.class)
                .getAnnotation(Query.class).value();

        assertThat(purge).contains("pg_try_advisory_xact_lock(hashtextextended('" + OtpKeyLock.PREFIX
                + "' || phone_number, 0))");
        assertThat(purge).doesNotContain("pg_advisory_xact_lock(");     // a try: the purge never waits on a customer
        // The predicate twice: in the subquery that picks the rows, and on the row
        // as it is when deleted (a writer may have committed since the statement began).
        assertThat(purge.split(java.util.regex.Pattern.quote(OtpRetryAttemptRepository.IDLE), -1)).hasSize(3);
    }
}
