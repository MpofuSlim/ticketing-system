package com.innbucks.userservice.service;

import com.innbucks.userservice.repository.OtpRetryAttemptRepository;
import com.innbucks.userservice.testsupport.RecordingTransactionManager;
import com.innbucks.userservice.testsupport.RecordingTransactionManager.Outcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link OtpRetryAttemptPurgeJob}: batches, each its own transaction, a cap per
 * run, an off switch and a metric. What the statement deletes, and that an index
 * serves it, is {@code OtpRetryAttemptPurgePostgresIT}'s.
 */
class OtpRetryAttemptPurgeJobTest {

    private static final Instant NOW = Instant.parse("2026-12-16T02:53:00Z");

    private final OtpRetryAttemptRepository repository = mock(OtpRetryAttemptRepository.class);
    private final RecordingTransactionManager tm = new RecordingTransactionManager();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    /** Each batch asked for: its size, and whether a transaction was open. */
    private final List<String> batches = new ArrayList<>();

    private OtpRetryAttemptPurgeJob job(boolean enabled, int batchSize, int maxPerRun, Integer... deleted) {
        Deque<Integer> answers = new ArrayDeque<>(Arrays.asList(deleted));
        // doAnswer, not when(): re-stubbing with when() would call the previous answer.
        doAnswer(inv -> {
            batches.add(inv.getArgument(3) + (RecordingTransactionManager.inTransaction() ? " in tx" : " NO tx"));
            return answers.isEmpty() ? 0 : answers.poll();
        }).when(repository).purgeIdle(any(), any(), any(), anyInt());
        OtpRetryAttemptPurgeJob job = new OtpRetryAttemptPurgeJob(repository, tm, meters, enabled, batchSize, maxPerRun);
        job.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        return job;
    }

    private double purged() {
        return meters.counter(OtpRetryAttemptPurgeJob.PURGED_METRIC).count();
    }

    @Test
    @DisplayName("idle = window started two days and one window ago, no lockout in force now, day over 24 hours ago")
    void theCutOffs() {
        job(true, 500, 50_000).purge();

        verify(repository).purgeIdle(NOW,
                NOW.minus(Duration.ofDays(2)).minus(Duration.ofMinutes(10)),
                NOW.minus(Duration.ofHours(24)),
                500);
    }

    @Test
    @DisplayName("batches until one comes back short, each in a transaction of its own")
    void batchesUntilAShortOne() {
        job(true, 500, 50_000, 500, 500, 120).purge();

        assertThat(batches).containsExactly("500 in tx", "500 in tx", "500 in tx");
        assertThat(tm.outcomes()).containsExactly(Outcome.COMMITTED, Outcome.COMMITTED, Outcome.COMMITTED);
        assertThat(purged()).isEqualTo(1120.0);
    }

    @Test
    @DisplayName("stops at max-per-run, the last batch only as big as what is left of it")
    void stopsAtTheCap() {
        job(true, 500, 1200, 500, 500, 200, 500).purge();

        assertThat(batches).containsExactly("500 in tx", "500 in tx", "200 in tx");
        assertThat(purged()).isEqualTo(1200.0);
    }

    @Test
    @DisplayName("nothing to delete: one empty batch, and the metric stays at zero")
    void nothingToDelete() {
        job(true, 500, 50_000).purge();

        assertThat(batches).containsExactly("500 in tx");
        assertThat(purged()).isZero();
    }

    @Test
    @DisplayName("switched off: no statement at all")
    void switchedOff() {
        job(false, 500, 50_000, 500).purge();

        verifyNoInteractions(repository);
        assertThat(tm.outcomes()).isEmpty();
    }

    @Test
    @DisplayName("a batch size out of range is held to 1..1000: each deleted row holds an advisory lock until its batch commits")
    void theBatchSize_isBounded() {
        job(true, 20_000, 50_000).purge();
        job(true, 0, 50_000).purge();

        assertThat(batches).containsExactly("1000 in tx", "1 in tx");
    }

    @Test
    @DisplayName("the metric is registered at zero, so its first increase is visible")
    void theMetric_isRegisteredAtZero() {
        job(true, 500, 50_000);

        assertThat(meters.find(OtpRetryAttemptPurgeJob.PURGED_METRIC).counter()).isNotNull()
                .satisfies(c -> assertThat(c.count()).isZero());
    }

    @Test
    @DisplayName("nightly, in UTC, from configuration; the job itself opens no transaction around its batches")
    void theSchedule() throws NoSuchMethodException {
        var purge = OtpRetryAttemptPurgeJob.class.getMethod("purge");
        Scheduled scheduled = purge.getAnnotation(Scheduled.class);

        assertThat(scheduled.cron()).isEqualTo("${otp.retry-purge.cron:0 53 2 * * *}");
        assertThat(scheduled.zone()).isEqualTo("UTC");
        assertThat(purge.getAnnotation(Transactional.class)).isNull();
        assertThat(OtpRetryAttemptPurgeJob.class.getAnnotation(Transactional.class)).isNull();
    }

    @Test
    @DisplayName("unlocked, and the class states why that is safe on N replicas (the CLAUDE.md replica rule)")
    void writtenReasonForNoLock() throws Exception {
        var purge = OtpRetryAttemptPurgeJob.class.getMethod("purge");
        assertThat(Arrays.stream(purge.getAnnotations()).map(a -> a.annotationType().getSimpleName()))
                .doesNotContain("SchedulerLock");
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/innbucks/userservice/service/OtpRetryAttemptPurgeJob.java"));
        assertThat(source).contains("IDEMPOTENT").contains("SAFE TO RUN CONCURRENTLY");
    }

    @Test
    @DisplayName("a failed batch stops the run; the rows wait for the next night")
    void aFailedBatch_stopsTheRun() {
        when(repository.purgeIdle(any(), any(), any(), eq(500)))
                .thenReturn(500)
                .thenThrow(new org.springframework.dao.QueryTimeoutException("slow"));
        OtpRetryAttemptPurgeJob job = new OtpRetryAttemptPurgeJob(repository, tm, meters, true, 500, 50_000);

        org.assertj.core.api.Assertions.assertThatThrownBy(job::purge)
                .isInstanceOf(org.springframework.dao.QueryTimeoutException.class);

        assertThat(tm.outcomes()).containsExactly(Outcome.COMMITTED, Outcome.ROLLED_BACK);
        assertThat(purged()).isEqualTo(500.0);
    }
}
