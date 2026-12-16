package com.innbucks.userservice.service;

import com.innbucks.userservice.repository.OtpRetryAttemptRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Deletes the {@code otp_retry_attempts} rows that decide nothing any more
 * (2026-12-16): one row per key that ever asked for a code, kept for ever
 * before this. A row goes once it has no lockout in force, its day is over (or
 * it has none), and its 10-minute window started more than {@link #IDLE} plus
 * one window ago, so it has counted nothing for two days
 * ({@link OtpRetryAttemptRepository#IDLE}). The next request for its key
 * starts from nothing, which is what the row would have given it.
 *
 * <p>In batches of {@code otp.retry-purge.batch-size}, each its own short
 * transaction, at most {@code otp.retry-purge.max-per-run} rows a run: a
 * backlog drains over several nights and never holds a long lock. A row whose
 * key's lock ({@link OtpKeyLock}) a send or a verify holds is skipped until the
 * next run. Counted on {@link #PURGED_METRIC}.
 *
 * <p><b>Why there is no {@code @SchedulerLock} (the CLAUDE.md replica rule).</b>
 * user-service has no ShedLock, and this job does not need one: each batch is a
 * single guarded {@code DELETE}, IDEMPOTENT (a second run deletes nothing the
 * first did not) and SAFE TO RUN CONCURRENTLY on N replicas. Two overlapping
 * batches skip each other's rows through the key locks (a try, never a wait),
 * and a row one deletes after the other's statement began is simply not found
 * again. Running once per replica per night costs one extra no-op statement
 * each. ({@code SupportAccessLogRetentionJob} and
 * {@code DeviceSecurityRetentionJob} run unlocked for the same reason.)
 */
@Component
@Slf4j
public class OtpRetryAttemptPurgeJob {

    /** Rows deleted. Registered at zero. */
    public static final String PURGED_METRIC = "user.otp.retry_rows_purged";
    /** How long a row has counted nothing before it may go. */
    static final Duration IDLE = Duration.ofDays(2);
    /**
     * The most rows one batch may delete, whatever the configuration says: each
     * deleted row holds its key's advisory lock until the batch commits, and
     * those come from Postgres's shared lock table (64 x max_connections slots).
     */
    static final int MAX_BATCH = 1000;

    private final OtpRetryAttemptRepository repository;
    private final TransactionTemplate tx;
    private final Counter purged;
    private final boolean enabled;
    private final int batchSize;
    private final int maxPerRun;
    private Clock clock = Clock.systemUTC();

    public OtpRetryAttemptPurgeJob(OtpRetryAttemptRepository repository,
                                   PlatformTransactionManager transactionManager,
                                   MeterRegistry meters,
                                   @Value("${otp.retry-purge.enabled:true}") boolean enabled,
                                   @Value("${otp.retry-purge.batch-size:500}") int batchSize,
                                   @Value("${otp.retry-purge.max-per-run:50000}") int maxPerRun) {
        this.repository = repository;
        this.tx = new TransactionTemplate(transactionManager);
        this.purged = Counter.builder(PURGED_METRIC)
                .description("otp_retry_attempts rows deleted by the daily purge: no lockout, day and window over, "
                        + "idle two days")
                .register(meters);
        this.enabled = enabled;
        this.batchSize = Math.min(Math.max(1, batchSize), MAX_BATCH);
        this.maxPerRun = Math.max(0, maxPerRun);
        if (this.batchSize != batchSize || this.maxPerRun != maxPerRun) {
            log.warn("otp.retry-purge out of range: batch-size {} used as {}, max-per-run {} used as {}",
                    batchSize, this.batchSize, maxPerRun, this.maxPerRun);
        }
    }

    /** Test seam: the clock the cut-offs are taken from. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    @Scheduled(cron = "${otp.retry-purge.cron:0 53 2 * * *}", zone = "UTC")
    public void purge() {
        if (!enabled) {
            log.debug("OTP retry-row purge is switched off (otp.retry-purge.enabled=false)");
            return;
        }
        Instant now = clock.instant();
        Instant idleBefore = now.minus(IDLE).minus(OtpService.RETRY_WINDOW);
        Instant dayEndedBefore = now.minus(OtpService.DAILY_WINDOW);
        int total = 0;
        while (total < maxPerRun) {
            int batch = Math.min(batchSize, maxPerRun - total);
            Integer deleted = tx.execute(status -> repository.purgeIdle(now, idleBefore, dayEndedBefore, batch));
            int n = deleted == null ? 0 : deleted;
            total += n;
            purged.increment(n);
            // A short batch means nothing more to delete now (or only rows whose
            // key a send or a verify holds, which wait for the next run).
            if (n < batch) break;
        }
        if (total > 0) {
            log.info("OTP retry-row purge deleted {} idle rows", total);
        }
        if (maxPerRun > 0 && total >= maxPerRun) {
            log.info("OTP retry-row purge stopped at otp.retry-purge.max-per-run={}; the rest goes next run",
                    maxPerRun);
        }
    }
}
