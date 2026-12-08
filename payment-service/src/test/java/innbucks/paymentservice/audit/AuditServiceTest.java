package innbucks.paymentservice.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * A09: pins the payment-service tamper-evident audit — every persisted row is
 * sealed with an HMAC over its immutable fields that matches a recompute, chained
 * to its predecessor for deletion evidence, and a broken audit path never breaks
 * the caller's money flow.
 */
class AuditServiceTest {

    private AuditEventRepository repo;
    private AuditChainHeadRepository chainHeadRepo;
    private AuditService service;

    @BeforeEach
    void setUp() {
        repo = mock(AuditEventRepository.class);
        // save echoes the row back (the DB would assign an id); the dbFailure
        // test re-stubs this to throw.
        when(repo.save(any(AuditEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        chainHeadRepo = mock(AuditChainHeadRepository.class);
        // Head starts at genesis (null chain_hmac), like the migration-seeded row.
        when(chainHeadRepo.lockHead()).thenReturn(Optional.of(new AuditChainHead(1, null, null)));
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new AuditService(repo, chainHeadRepo, new ObjectMapper(), txManager, "test-audit-hmac-secret");
    }

    @Test
    void record_sealsRowWithAnHmacThatMatchesARecompute() {
        service.recordSuccess(
                AuditEventType.PAYMENT_CONFIRMED,
                "system", AuditService.ACTOR_TYPE_SYSTEM,
                "pay-123", "PAYMENT",
                Map.of("to", "SUCCEEDED", "amount", "50.00"), AuditContext.none());

        ArgumentCaptor<AuditEvent> saved = ArgumentCaptor.forClass(AuditEvent.class);
        verify(repo).save(saved.capture());
        AuditEvent row = saved.getValue();
        assertEquals("PAYMENT_CONFIRMED", row.getEventType());
        assertEquals("SUCCESS", row.getOutcome());
        assertNotNull(row.getRowHmac(), "row must be sealed before persistence");
        assertEquals(service.computeHmac(row), row.getRowHmac(),
                "stored HMAC must match a recompute over the same row");
    }

    @Test
    void computeHmac_isDeterministic_andTamperSensitive() {
        AuditEvent row = AuditEvent.builder()
                .occurredAt(java.time.Instant.parse("2026-07-07T10:00:00Z"))
                .eventType("PAYMENT_FAILED").outcome("FAILURE")
                .actorId("system").actorType("SYSTEM")
                .targetId("pay-9").targetType("PAYMENT")
                .failureReason("expired").metadata("{\"to\":\"EXPIRED\"}")
                .build();

        String h1 = service.computeHmac(row);
        assertEquals(h1, service.computeHmac(row), "same row must hash the same");

        row.setOutcome("SUCCESS"); // an attacker flips a FAILURE to look SUCCESS
        assertNotEquals(h1, service.computeHmac(row), "any field change must change the HMAC");
    }

    @Test
    void computeHmac_differentKey_differentTag() {
        AuditEvent row = AuditEvent.builder()
                .occurredAt(java.time.Instant.parse("2026-07-07T10:00:00Z"))
                .eventType("PAYMENT_RECON_DISCREPANCY").outcome("FAILURE")
                .actorType("SYSTEM").targetType("RECON_RUN").build();

        AuditService other = new AuditService(repo, chainHeadRepo, new ObjectMapper(),
                mock(PlatformTransactionManager.class), "a-different-secret");
        assertNotEquals(service.computeHmac(row), other.computeHmac(row),
                "the HMAC key is what a DB-only attacker lacks — a different key must yield a different tag");
    }

    @Test
    void record_dbFailureIsSwallowed_neverBreaksThePaymentFlow() {
        when(repo.save(any(AuditEvent.class)))
                .thenThrow(new DataIntegrityViolationException("simulated audit DB outage"));

        assertDoesNotThrow(() -> service.recordSuccess(
                AuditEventType.PAYMENT_CODE_GENERATED,
                "system", AuditService.ACTOR_TYPE_SYSTEM,
                "pay-123", "PAYMENT", null, AuditContext.none()));
    }

    @Test
    void record_sealsAndChainsRow_thenAdvancesHead() {
        when(repo.save(any(AuditEvent.class))).thenAnswer(inv -> {
            AuditEvent e = inv.getArgument(0);
            e.setId(77L);                            // DB assigns the id on save
            return e;
        });

        service.recordSuccess(
                AuditEventType.PAYMENT_CONFIRMED,
                "system", AuditService.ACTOR_TYPE_SYSTEM,
                "pay-123", "PAYMENT", null, AuditContext.none());

        ArgumentCaptor<AuditEvent> savedRow = ArgumentCaptor.forClass(AuditEvent.class);
        verify(repo).save(savedRow.capture());
        AuditEvent row = savedRow.getValue();
        assertNotNull(row.getRowHmac(), "row must be content-sealed");
        assertNotNull(row.getChainHmac(), "row must be chained to its predecessor");
        // Genesis link: prev chain is null (fresh head).
        assertEquals(service.computeChainHmac(null, row.getRowHmac()), row.getChainHmac(),
                "chain_hmac must be HMAC(prevChain, rowHmac) with the seeded genesis predecessor");

        // The head advances to this row's chain tag + id for the next write.
        ArgumentCaptor<AuditChainHead> savedHead = ArgumentCaptor.forClass(AuditChainHead.class);
        verify(chainHeadRepo).save(savedHead.capture());
        assertEquals(row.getChainHmac(), savedHead.getValue().getChainHmac());
        assertEquals(77L, savedHead.getValue().getLastEventId());
    }

    @Test
    void computeChainHmac_bindsPredecessor_soDeletingARowIsDetectable() {
        String rowHmac = "a".repeat(64);
        String genesis = service.computeChainHmac(null, rowHmac);

        assertEquals(genesis, service.computeChainHmac(null, rowHmac), "same inputs -> same tag");
        // A different predecessor MUST change the link — that's what makes a
        // deleted/reordered row break the chain at the next surviving row.
        assertNotEquals(genesis, service.computeChainHmac("deadbeef".repeat(8), rowHmac),
                "a different predecessor chain must yield a different link");
    }

    @Test
    void record_sealsATimeTheColumnCanHoldExactly() {
        // Postgres keeps occurred_at to the microsecond. A sealed time with
        // nanoseconds reads back different and fails its own HMAC.
        for (int i = 0; i < 20; i++) {
            service.recordSuccess(
                    AuditEventType.values()[0],
                    "system", AuditService.ACTOR_TYPE_SYSTEM,
                    "t-" + i, "TARGET", null, AuditContext.none());
        }
        ArgumentCaptor<AuditEvent> saved = ArgumentCaptor.forClass(AuditEvent.class);
        verify(repo, times(20)).save(saved.capture());
        for (AuditEvent row : saved.getAllValues()) {
            assertEquals(0, row.getOccurredAt().getNano() % 1_000,
                    "occurred_at must be whole microseconds: " + row.getOccurredAt());
            assertEquals(service.computeHmac(row), row.getRowHmac());
        }
    }

    @Test
    void aLongCorrelationIdInTheLogContext_isCutToTheColumn_andTheRowIsStillSealed() {
        // FC-95 backstop: whatever reaches the MDC, the row is written.
        org.slf4j.MDC.put("correlationId", "x".repeat(500));
        try {
            service.recordSuccess(AuditEventType.PAYMENT_CONFIRMED, "system", AuditService.ACTOR_TYPE_SYSTEM,
                    "pay-123", "PAYMENT", Map.of(), AuditContext.none());
        } finally {
            org.slf4j.MDC.remove("correlationId");
        }
        ArgumentCaptor<AuditEvent> saved = ArgumentCaptor.forClass(AuditEvent.class);
        verify(repo).save(saved.capture());
        assertEquals(64, saved.getValue().getCorrelationId().length());
        assertEquals(service.computeHmac(saved.getValue()), saved.getValue().getRowHmac());
    }
}
