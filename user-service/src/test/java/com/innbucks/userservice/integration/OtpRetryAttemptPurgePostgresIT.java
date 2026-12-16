package com.innbucks.userservice.integration;

import com.innbucks.userservice.entity.OtpRetryAttempt;
import com.innbucks.userservice.repository.OtpRetryAttemptRepository;
import com.innbucks.userservice.service.OtpRetryAttemptPurgeJob;
import com.innbucks.userservice.testsupport.PostgresIntegrationTestBase;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The nightly purge of {@code otp_retry_attempts} (2026-12-16) against real
 * Postgres: it deletes exactly the rows that decide nothing any more, skips a
 * row whose key a send or a verify holds, batches and stops at its cap, and its
 * statement is served by V62's index (EXPLAINed over twenty thousand live rows).
 *
 * <p>Rows are written through the entity, as the service writes them, so their
 * times are stored exactly as the purge's bound instants compare them.
 */
class OtpRetryAttemptPurgePostgresIT extends PostgresIntegrationTestBase {

    private static final String PREFIX = "it-purge-";

    @Autowired OtpRetryAttemptPurgeJob job;
    @Autowired OtpRetryAttemptRepository retries;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired MeterRegistry meters;

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM otp_retry_attempts WHERE phone_number LIKE ?", PREFIX + "%");
    }

    @Test
    @DisplayName("deletes only rows with no lockout in force, their day over and two days idle; a row whose key is busy waits")
    void deletesOnlyTheRowsThatDecideNothing() throws Exception {
        Instant now = Instant.now();
        Instant threeDaysAgo = now.minus(Duration.ofDays(3));
        row("idle", 2, threeDaysAgo, null, 5, threeDaysAgo);
        row("idle-from-before-v59", 4, threeDaysAgo, threeDaysAgo.plus(Duration.ofMinutes(30)), 0, null);
        row("locked", 4, threeDaysAgo, now.plus(Duration.ofMinutes(10)), 3, threeDaysAgo);
        row("day-not-over", 1, threeDaysAgo, null, 20, now.minus(Duration.ofHours(1)));
        row("one-day-idle", 1, now.minus(Duration.ofDays(1)), null, 1, now.minus(Duration.ofDays(1)));
        // Two days since its window started, but its window may have counted a
        // code up to ten minutes after that: not two days idle yet.
        Instant twoDaysFiveMinutes = now.minus(Duration.ofDays(2)).minus(Duration.ofMinutes(5));
        row("inside-the-margin", 3, twoDaysFiveMinutes, null, 3, twoDaysFiveMinutes);
        row("busy", 1, threeDaysAgo, null, 1, threeDaysAgo);
        double before = purgedMetric();

        // A send or a verify of the "busy" key holds its lock while the purge runs.
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() ->
                new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                            (ResultSetExtractor<Void>) rs -> null, "otp-send:" + PREFIX + "busy");
                    held.countDown();
                    try {
                        assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
        assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();

        job.purge();

        assertThat(keys()).containsExactlyInAnyOrder(
                "locked", "day-not-over", "one-day-idle", "inside-the-margin", "busy");
        assertThat(purgedMetric() - before).isEqualTo(2.0);

        // The key is free again: the next run takes it.
        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
        job.purge();

        assertThat(keys()).containsExactlyInAnyOrder("locked", "day-not-over", "one-day-idle", "inside-the-margin");
        assertThat(purgedMetric() - before).isEqualTo(3.0);
    }

    @Test
    @DisplayName("batches, each its own transaction, and stops at max-per-run: the rest goes next run")
    void batchesAndStopsAtTheCap() {
        Instant threeDaysAgo = Instant.now().minus(Duration.ofDays(3));
        for (int i = 1; i <= 5; i++) row("batch-" + i, 1, threeDaysAgo, null, 1, threeDaysAgo);
        SimpleMeterRegistry runMeters = new SimpleMeterRegistry();
        OtpRetryAttemptPurgeJob small = new OtpRetryAttemptPurgeJob(retries, transactionManager, runMeters,
                true, 2, 3);

        small.purge();
        assertThat(keys()).hasSize(2);
        assertThat(runMeters.counter(OtpRetryAttemptPurgeJob.PURGED_METRIC).count()).isEqualTo(3.0);

        small.purge();
        assertThat(keys()).isEmpty();
        assertThat(runMeters.counter(OtpRetryAttemptPurgeJob.PURGED_METRIC).count()).isEqualTo(5.0);
    }

    @Test
    @DisplayName("the purge's statement: on a quiet night idx_otp_retry_attempts_window_starts (V62) finds the batch; on a backlog the batch is picked once and deleted by key")
    void thePurge_isServedByTheIndex() throws Exception {
        Instant now = Instant.now();
        Instant threeDaysAgo = now.minus(Duration.ofDays(3));
        // Twenty thousand live keys and a handful of idle ones: a quiet night.
        row("live-template", 1, now.minus(Duration.ofMinutes(1)), null, 1, now.minus(Duration.ofMinutes(1)));
        copies("live-template", "live-", 20_000);
        for (int i = 1; i <= 5; i++) row("old-" + i, 1, threeDaysAgo, null, 1, threeDaysAgo);
        jdbc.execute("ANALYZE otp_retry_attempts");

        String quietNight = explainPurge(now);
        System.out.println("OTP retry-row purge plan, a quiet night:\n" + quietNight);
        // The batch is picked once, through the index, and nothing scans the table.
        assertThat(quietNight).contains("InitPlan").contains("Index Scan using idx_otp_retry_attempts_window_starts")
                .doesNotContain("Seq Scan");

        // Twenty thousand idle keys as well: the first night after the deploy.
        row("old-template", 1, threeDaysAgo, null, 1, threeDaysAgo);
        copies("old-template", "old-copy-", 20_000);
        jdbc.execute("ANALYZE otp_retry_attempts");

        String backlog = explainPurge(now);
        System.out.println("OTP retry-row purge plan, a backlog:\n" + backlog);
        // Half the table is idle now, so Postgres may read the table in order and
        // stop at the batch's 500th match rather than use the index: either way
        // the batch is picked ONCE, under its LIMIT, and the delete itself goes by
        // primary key, never scanning the table again for every row.
        assertThat(backlog).contains("InitPlan").contains("Limit")
                .contains("Index Scan using otp_retry_attempts_pkey on otp_retry_attempts ")
                .contains("Index Cond: (id = ANY ($0))");

        long started = System.nanoTime();
        job.purge();
        System.out.printf("OTP retry-row purge: 20,006 idle rows among 40,007 deleted in %d ms%n",
                (System.nanoTime() - started) / 1_000_000);
        assertThat(keys()).filteredOn(k -> k.startsWith("old")).isEmpty();
        assertThat(keys()).hasSize(20_001);
    }

    @Test
    @DisplayName("the metric is registered at start-up")
    void theMetric_isRegistered() {
        assertThat(meters.find(OtpRetryAttemptPurgeJob.PURGED_METRIC).counter()).isNotNull();
    }

    // ---- helpers --------------------------------------------------------------------

    private void row(String key, int attempts, Instant windowStartsAt, Instant lockedUntil,
                     int sentToday, Instant dayStartsAt) {
        retries.save(OtpRetryAttempt.builder().phoneNumber(PREFIX + key).attemptCount(attempts)
                .windowStartsAt(windowStartsAt).lockedUntil(lockedUntil)
                .dailySendCount(sentToday).dailyWindowStartsAt(dayStartsAt).build());
    }

    /** {@code count} rows keyed {@code PREFIX + prefix + n}, with the template row's stored times. */
    private void copies(String template, String prefix, int count) {
        jdbc.update("INSERT INTO otp_retry_attempts "
                + "(phone_number, attempt_count, window_starts_at, locked_until, daily_send_count, daily_window_starts_at) "
                + "SELECT ? || g, t.attempt_count, t.window_starts_at, t.locked_until, t.daily_send_count, "
                + "t.daily_window_starts_at FROM generate_series(1, ?) g CROSS JOIN "
                + "(SELECT * FROM otp_retry_attempts WHERE phone_number = ?) t",
                PREFIX + prefix, count, PREFIX + template);
    }

    /** EXPLAIN of the purge's own statement, bound through Hibernate as the job binds it. */
    private String explainPurge(Instant now) throws NoSuchMethodException {
        String sql = OtpRetryAttemptRepository.class
                .getMethod("purgeIdle", Instant.class, Instant.class, Instant.class, int.class)
                .getAnnotation(Query.class).value();
        List<?> lines = new TransactionTemplate(transactionManager).execute(status ->
                entityManager.createNativeQuery("EXPLAIN " + sql)
                        .setParameter("now", now)
                        .setParameter("idleBefore", now.minus(Duration.ofDays(2)).minus(Duration.ofMinutes(10)))
                        .setParameter("dayEndedBefore", now.minus(Duration.ofHours(24)))
                        .setParameter("batch", 500)
                        .getResultList());
        return lines.stream().map(String::valueOf).collect(Collectors.joining("\n"));
    }

    /** This test's rows that are left, without the prefix. */
    private List<String> keys() {
        return jdbc.queryForList("SELECT substring(phone_number from ?) FROM otp_retry_attempts "
                + "WHERE phone_number LIKE ?", String.class, PREFIX.length() + 1, PREFIX + "%");
    }

    private double purgedMetric() {
        Counter counter = meters.find(OtpRetryAttemptPurgeJob.PURGED_METRIC).counter();
        assertThat(counter).isNotNull();
        return counter.count();
    }
}
