package com.innbucks.userservice.repository;

import com.innbucks.userservice.entity.OtpRetryAttempt;
import com.innbucks.userservice.service.OtpKeyLock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface OtpRetryAttemptRepository extends JpaRepository<OtpRetryAttempt, Long> {

    Optional<OtpRetryAttempt> findByPhoneNumber(String phoneNumber);

    /**
     * After a right code: the 10-minute count and any lockout start again (the
     * window from {@code now}), as deleting the row did; the day's count and its
     * start stay (2026-12-16). Deleting the row reset the daily cap for anyone who
     * can read their own codes. One statement: the row is never read and saved
     * back. Run under the key's lock ({@link OtpKeyLock}), like every writer.
     */
    @Modifying
    @Query("update OtpRetryAttempt a set a.attemptCount = 0, a.windowStartsAt = :now, a.lockedUntil = null"
            + " where a.phoneNumber = :key")
    int restartShortWindow(@Param("key") String key, @Param("now") Instant now);

    /**
     * A row that decides nothing any more: no lockout in force, its day over
     * (or none counted, a row from before V61), and its 10-minute window started
     * before {@code :idleBefore} (the job passes two days and one window ago).
     * Every count a row records falls within one window of its
     * {@code window_starts_at}, or moves it (a new window, a right code), so such
     * a row has counted nothing for two days. Deleting it changes no answer: the
     * next request for its key starts from nothing, as it would start a new
     * window and a new day on the row.
     */
    String IDLE = "window_starts_at < :idleBefore"
            + " AND (locked_until IS NULL OR locked_until <= :now)"
            + " AND (daily_window_starts_at IS NULL OR daily_window_starts_at <= :dayEndedBefore)";

    /**
     * One batch of {@code OtpRetryAttemptPurgeJob}: deletes up to {@code :batch}
     * {@link #IDLE} rows. The batch is picked ONCE ({@code ARRAY(...)} is an
     * init-plan), through {@code idx_otp_retry_attempts_window_starts} (V62), and
     * deleted by primary key. As {@code id IN (...)} the planner was free to run
     * the subquery again for every row of the outer scan (a nested-loop semi-join
     * over a backlog), and each run tries the locks again.
     *
     * <p>A row whose key's lock ({@link OtpKeyLock}) another transaction holds is
     * skipped, never waited for: that is a send or a verify in progress, which may
     * have read the row and be about to write it. The lock taken here makes the
     * next writer of a deleted row's key wait for this batch to commit, then find
     * no row and start one. {@code IDLE} is checked again on the row as it is when
     * deleted, because a writer that committed after this statement began (its
     * lock already released) is not seen by the subquery.
     */
    @Modifying
    @Query(value = "DELETE FROM otp_retry_attempts WHERE id = ANY (ARRAY("
            + "SELECT id FROM otp_retry_attempts WHERE " + IDLE
            + " AND pg_try_advisory_xact_lock(hashtextextended('" + OtpKeyLock.PREFIX + "' || phone_number, 0))"
            + " LIMIT :batch)) AND " + IDLE,
            nativeQuery = true)
    int purgeIdle(@Param("now") Instant now, @Param("idleBefore") Instant idleBefore,
                  @Param("dayEndedBefore") Instant dayEndedBefore, @Param("batch") int batch);
}
