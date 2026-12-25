package com.innbucks.userservice.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.userservice.entity.AuditChainHead;
import com.innbucks.userservice.entity.AuditEvent;
import com.innbucks.userservice.repository.AuditChainHeadRepository;
import com.innbucks.userservice.repository.AuditEventRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TIC-184: a best-effort audit row written from inside a caller's transaction
 * waits for that transaction to end, so the request never holds its own
 * connection while asking the pool for the audit's. It is written whether the
 * caller committed or rolled back, and outside a transaction it is written at
 * once, as before. user-service and payment-service keep identical copies.
 */
class AuditDeferredWriteTest {

    private AuditEventRepository repo;
    private PlatformTransactionManager txManager;
    private AuditService service;

    @BeforeEach
    void setUp() {
        repo = mock(AuditEventRepository.class);
        when(repo.save(any(AuditEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        AuditChainHeadRepository chainHeadRepo = mock(AuditChainHeadRepository.class);
        when(chainHeadRepo.lockHead()).thenReturn(Optional.of(new AuditChainHead(1, null, null)));
        txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new AuditService(repo, chainHeadRepo, new ObjectMapper(), txManager, "test-audit-hmac-secret");
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
        service.drainDeferredWrites();
    }

    private void record() {
        service.recordFailure(AuditEventType.AUTH_LOGIN_FAILURE, "someone@example.com", AuditService.ACTOR_TYPE_ANONYMOUS,
                null, null, "bad credentials", Map.of(), AuditContext.none());
    }

    private static void beginCallerTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    /** What the transaction manager does when the caller's transaction ends. */
    private static void endCallerTransaction(int status) {
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        syncs.forEach(s -> s.afterCompletion(status));
    }

    @Test
    void insideATransaction_theRowWaitsForItToEnd_andIsWrittenAfterACommit() {
        beginCallerTransaction();
        record();
        verify(txManager, never()).getTransaction(any());
        verify(repo, never()).save(any());

        endCallerTransaction(TransactionSynchronization.STATUS_COMMITTED);

        verify(repo, timeout(5_000)).save(any(AuditEvent.class));
    }

    @Test
    void aRolledBackCaller_stillLeavesItsRow() {
        beginCallerTransaction();
        record();
        endCallerTransaction(TransactionSynchronization.STATUS_ROLLED_BACK);

        verify(repo, timeout(5_000)).save(any(AuditEvent.class));
    }

    @Test
    void outsideATransaction_theRowIsWrittenAtOnce() {
        record();
        verify(repo).save(any(AuditEvent.class));
    }

    @Test
    void withDeferralOff_theRowIsWrittenInsideTheCall() {
        service.setDeferInTransaction(false);
        beginCallerTransaction();
        record();
        verify(repo).save(any(AuditEvent.class));
    }

    /**
     * A required row (user-service only) locks the chain head in the caller's own
     * transaction. A best-effort row written at once after it, in a transaction of
     * its own, would wait for that lock, and so for its own caller, for ever.
     */
    @Test
    void afterARequiredRow_theRowWaitsForTheCaller_evenWithDeferralOff() {
        service.setDeferInTransaction(false);
        beginCallerTransaction();
        service.recordRequired(AuditEventType.USER_ROLES_CHANGED, "admin@example.com", AuditService.ACTOR_TYPE_USER,
                "42", AuditService.TARGET_TYPE_USER, Map.of(), AuditContext.none());
        record();
        verify(repo, times(1)).save(any(AuditEvent.class));

        endCallerTransaction(TransactionSynchronization.STATUS_COMMITTED);

        verify(repo, timeout(5_000).times(2)).save(any(AuditEvent.class));
    }
}
