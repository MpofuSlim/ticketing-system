package com.innbucks.userservice.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Wrong-password strikes per (account, client address) — TIC-186, owner
 * decision 2026-12-16. Seven wrong passwords lock the account for the address
 * they came from, never for everyone: an account-wide lock let anyone who knew
 * a sign-in email keep its owner out for as long as they kept typing.
 *
 * <p>The address is {@code ClientAddress.rateLimitKey} (an IPv6 client by its
 * /64), carried on {@link AuditContext#addressKey()}. Every write is atomic in
 * the database, so concurrent wrong passwords can never both read the same
 * count. {@link JdbcLoginLockoutStore} is the one implementation in main code.
 */
public interface LoginLockoutStore {

    /** The longest address key kept; a longer one is cut (the column is 80). */
    int MAX_ADDRESS_KEY = 80;

    /** The key a call with no address counts under. */
    String NO_ADDRESS = "none";

    /**
     * The key the 2FA step counts under: per ACCOUNT, not per address (a
     * caller there already holds the password, so locking them out of the
     * second factor is no denial of service to anyone else). Never a client
     * address: those start {@code ip:} or {@code peer:}.
     */
    String MFA_STEP = "mfa";

    /**
     * The key wrong CURRENT passwords at {@code POST /auth/change-password} count
     * under: per ACCOUNT, like the 2FA step, because a caller there already holds
     * a session. It stops only the password change: sign-in never reads it, so it
     * keeps nobody out.
     */
    String CHANGE_PASSWORD_STEP = "change-password";

    /** What is recorded for one (account, address). */
    record State(int failedAttempts, Instant lockedUntil) {
        public boolean lockedAt(Instant now) {
            return lockedUntil != null && lockedUntil.isAfter(now);
        }

        public boolean lockElapsedAt(Instant now) {
            return lockedUntil != null && !lockedUntil.isAfter(now);
        }
    }

    /** The outcome of one wrong password. {@code justLocked} is true exactly once per lock. */
    record Strike(int attempts, Instant lockedUntil, boolean justLocked) {
    }

    /**
     * The account's password-step lockouts as support sees them (every address;
     * the 2FA step and the password change left out, because neither stops the
     * password step): the latest live lock and the highest live count.
     */
    record Summary(Instant lockedUntil, int failedAttempts) {
        public static final Summary NONE = new Summary(null, 0);
    }

    Optional<State> find(long userId, String addressKey);

    /**
     * Records one wrong password, atomically: a lock that has ended restarts the
     * count at 1; reaching {@code max} stamps {@code now + lockFor}.
     */
    Strike strike(long userId, String addressKey, Instant now, int max, Duration lockFor);

    /** A correct password from this address: its strikes and lock go. */
    void clear(long userId, String addressKey);

    /** A password reset, an unlock by support, an invite accepted: every address starts clean. */
    void clearAll(long userId);

    Summary summary(long userId, Instant now);

    /**
     * Whether ANY strike or lock of the account still counts at {@code now}: every
     * address, the 2FA step and the password change. What support's Unlock asks
     * before it says there was nothing to unlock.
     */
    boolean hasLiveStrikes(long userId, Instant now);

    /** Deletes rows untouched since {@code before} whose lock (if any) has ended. Returns the count. */
    int purgeIdleBefore(Instant before, Instant now);

    static String normalise(String addressKey) {
        if (addressKey == null || addressKey.isBlank()) {
            return NO_ADDRESS;
        }
        String k = addressKey.strip();
        return k.length() <= MAX_ADDRESS_KEY ? k : k.substring(0, MAX_ADDRESS_KEY);
    }
}
