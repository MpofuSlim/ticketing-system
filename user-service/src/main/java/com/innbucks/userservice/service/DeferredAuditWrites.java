package com.innbucks.userservice.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Takes a best-effort audit write off the request's database connection
 * (TIC-184).
 *
 * <p>{@code AuditService.record} writes in a transaction of its own, and most
 * callers call it from inside theirs (a payment transition, a failed sign-in).
 * The request then held its own pooled connection while asking the pool for a
 * second one, and queued on the chain-head row lock with both. With pools of
 * 15, about 15 audited requests at once each held one connection and waited
 * for another: the whole service stalled until the pool's 30 s timeout, so a
 * flood of failed sign-ins or payments starved every other request.
 *
 * <p>Inside a transaction the write now waits for that transaction to end
 * (committed or rolled back: a refused request still leaves its row, as
 * before) and then runs on ONE writer thread, which holds one connection at a
 * time. Chain writes were already one at a time under the head lock, so this
 * costs no throughput. Outside a transaction the caller writes as before.
 *
 * <p>The queue is bounded. A full queue drops the row and says so
 * ({@code onDropped}): a lost row is an audit gap, which the best-effort path
 * already accepts; an unbounded queue would be a memory leak under the very
 * flood this guards against. On shutdown the queue is drained for up to 15 s.
 *
 * <p>Services share no code: user-service and payment-service each keep a
 * copy of this class; change them together.
 */
@Slf4j
final class DeferredAuditWrites {

    private final ThreadPoolExecutor writer;

    DeferredAuditWrites(int capacity) {
        this.writer = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, capacity)), r -> {
                    Thread t = new Thread(r, "audit-writer");
                    t.setDaemon(true);
                    return t;
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * Whether the caller is inside a transaction this class can wait for. Only
     * then does {@link #afterTransaction} defer; otherwise the caller writes now.
     */
    static boolean inTransaction() {
        return TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive();
    }

    /**
     * Run {@code write} on the writer thread once the current transaction ends,
     * whatever its outcome. Call only when {@link #inTransaction()} is true.
     */
    void afterTransaction(Runnable write, Runnable onDropped) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                submit(write, onDropped);
            }
        });
    }

    void submit(Runnable write, Runnable onDropped) {
        try {
            writer.execute(write);
        } catch (RejectedExecutionException e) {
            onDropped.run();
        }
    }

    /** Rows waiting to be written (for tests and the log). */
    int queued() {
        return writer.getQueue().size();
    }

    void shutdown() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(15, TimeUnit.SECONDS)) {
                log.error("AUDIT_WRITE_FAILED {} audit rows were still queued at shutdown and are lost",
                        writer.getQueue().size());
                writer.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            writer.shutdownNow();
        }
    }
}
