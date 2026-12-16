package com.innbucks.userservice.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.TreeSet;

/**
 * The lock every writer of an SMS code's rows takes first: the key's
 * {@code otps} row (the code) and its {@code otp_retry_attempts} row (the send
 * quota), where the key is the code's key exactly as stored (a phone, an email
 * address, or a prefixed key such as {@code gate-sign-in:<phone>}).
 *
 * <p>A transaction-scoped advisory lock, so it is released when the transaction
 * that took it commits or rolls back. Taken by every send's issuing phase and
 * its revert, every verify before the code is read, the support reset's code
 * write, and the deletes of a key's codes when an account is deactivated,
 * signed out everywhere or its registration rejected. So requests for one key
 * queue and each sees what the one before it committed: concurrent sends each
 * read the same counter before it (and each sent an SMS); concurrent guesses
 * were each tried against the code before any miss was counted; and a send
 * could replace a code under a verify of it. Never held across a message: the
 * phases that take it commit before anything is sent.
 *
 * <p>The purge of idle {@code otp_retry_attempts} rows tries the same lock in
 * its SQL ({@code OtpRetryAttemptRepository.purgeIdle}), so it spells
 * {@link #PREFIX} too. The expired-code sweep ({@code OtpService.purgeExpired})
 * takes none: it deletes only expired codes, which no verify can match and no
 * miss can count, and a send replaces a key's code with a bulk delete that
 * finds nothing to do if the sweep got there first.
 */
@Component
public class OtpKeyLock {

    /** Keyed by a 64-bit hash: a collision only makes two keys queue together, never lets one skip the lock. */
    public static final String LOCK_SQL = "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))";
    /** Namespaces the lock's text, so no other advisory lock in the service can share its keys. */
    public static final String PREFIX = "otp-send:";

    private final JdbcTemplate jdbc;

    public OtpKeyLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Takes {@code key}'s lock for the rest of the current transaction, waiting
     * for whoever holds it. Refused outside a transaction: an {@code _xact_} lock
     * taken there would be released at once.
     */
    public void lock(String key) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The OTP key lock is held only inside a transaction");
        }
        jdbc.query(LOCK_SQL, (ResultSetExtractor<Void>) rs -> null, PREFIX + key);
    }

    /**
     * Several keys' locks, always in one order (sorted; blanks and repeats
     * skipped), so two transactions that each take two of them queue rather than
     * deadlock.
     */
    public void lockAll(String... keys) {
        TreeSet<String> ordered = new TreeSet<>();
        for (String key : keys) {
            if (key != null && !key.isBlank()) ordered.add(key);
        }
        ordered.forEach(this::lock);
    }
}
