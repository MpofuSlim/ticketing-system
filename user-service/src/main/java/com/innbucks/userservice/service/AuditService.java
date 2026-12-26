package com.innbucks.userservice.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.userservice.entity.AuditChainHead;
import com.innbucks.userservice.entity.AuditEvent;
import com.innbucks.userservice.repository.AuditChainHeadRepository;
import com.innbucks.userservice.repository.AuditEventRepository;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Map;

/**
 * Writes append-only rows to the {@code audit_events} table for
 * security-sensitive actions (auth events, admin operations,
 * password changes, etc.).
 *
 * <h2>Transactional isolation</h2>
 * Every best-effort {@code record(...)} call runs in a REQUIRES_NEW transaction
 * managed by {@link TransactionTemplate}, after the caller's transaction when
 * there is one ({@link DeferredAuditWrites}). Two properties follow:
 * <ul>
 *   <li><b>Survives caller rollback</b> — a /auth/login that throws
 *       and rolls back STILL persists the audit row, so an attacker
 *       can't suppress their own audit trail by crashing the
 *       request mid-flight.</li>
 *   <li><b>Doesn't fail caller</b> — exceptions from the audit
 *       write are caught and logged inside {@code record(...)} so
 *       a transient DB hiccup on the audit path doesn't bubble up
 *       and reject an otherwise-valid login.</li>
 * </ul>
 *
 * <p>This is a deliberate trade-off: an audit gap is preferable to
 * a hard outage. Operators reading the application logs will see
 * the {@code AUDIT_WRITE_FAILED} signal and can reconcile from
 * other sources (gateway access log, OTel spans).
 *
 * <p>{@link #recordRequired} is the other way round: its row is part of the
 * CALLER's transaction, on the caller's own connection, so the change and its
 * row commit together or not at all.
 *
 * <h2>Sensitive data</h2>
 * Callers MUST NOT pass passwords, raw tokens, OTP codes, or PIN
 * material in {@code metadata}. Identifiers (email / msisdn) are
 * acceptable because they're already in {@code users} alongside
 * the {@code actor_id} this row points at. Phone numbers in
 * metadata should use the last-4 masking the rest of the codebase
 * uses for log lines.
 */
@Service
@Slf4j
public class AuditService {

    public static final String OUTCOME_SUCCESS = "SUCCESS";
    public static final String OUTCOME_FAILURE = "FAILURE";

    public static final String ACTOR_TYPE_USER = "USER";
    public static final String ACTOR_TYPE_ANONYMOUS = "ANONYMOUS";
    public static final String ACTOR_TYPE_SYSTEM = "SYSTEM";

    public static final String TARGET_TYPE_USER = "USER";
    /** Target of the ROLE_* events (V35); the target id is the role name. */
    public static final String TARGET_TYPE_ROLE = "ROLE";
    /** Target of the ORGANIZATION_* events (V39); the target id is the organization id. */
    public static final String TARGET_TYPE_ORGANIZATION = "ORGANIZATION";
    /** Target of the POS_API_KEY_* events (V51); the target id is the key id. */
    public static final String TARGET_TYPE_POS_API_KEY = "POS_API_KEY";

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    /** Field separator for the canonical HMAC input — the ASCII Unit Separator,
     *  which cannot appear in any of the hashed values, so field boundaries are
     *  unambiguous (no delimiter-injection across fields). */
    private static final char SEP = '\u001F';

    private final AuditEventRepository repository;
    private final AuditChainHeadRepository chainHeadRepository;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    /** Joins the caller's transaction ({@link #recordRequired}); opens one only when there is none. */
    private final TransactionTemplate callersTransaction;
    /** At most this many rows wait for the writer thread (TIC-184); more are dropped and logged. */
    static final int DEFERRED_QUEUE_CAPACITY = 5000;
    private final DeferredAuditWrites deferredWrites = new DeferredAuditWrites(DEFERRED_QUEUE_CAPACITY);
    private boolean deferInTransaction = true;
    private final SecretKeySpec hmacKey;

    /**
     * {@code security.audit.write_failed} — alerted ({@code AuditWriteFailed}).
     * Field-injected and optional so the plain unit tests that construct this
     * class directly need no registry; null there means the counter is skipped.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.innbucks.userservice.config.SecurityMetrics securityMetrics;

    public AuditService(AuditEventRepository repository,
                        AuditChainHeadRepository chainHeadRepository,
                        ObjectMapper objectMapper,
                        PlatformTransactionManager transactionManager,
                        @Value("${audit.hmac-secret:change-me-audit-hmac-secret}") String hmacSecret) {
        this.repository = repository;
        this.chainHeadRepository = chainHeadRepository;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.callersTransaction = new TransactionTemplate(transactionManager);
        this.callersTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRED);
        this.hmacKey = new SecretKeySpec(hmacSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
    }

    /**
     * Persist one audit row. Any exception during the write is
     * caught, logged, and swallowed — the caller's flow is never
     * interrupted by an audit failure.
     *
     * <p>{@code context} carries the network-side fields (ip,
     * userAgent); pass {@link AuditContext#none()} when the call
     * site doesn't have an HTTP request handy (background jobs).
     */
    public void record(AuditEventType type,
                       String outcome,
                       String actorId,
                       String actorType,
                       String targetId,
                       String targetType,
                       String failureReason,
                       Map<String, Object> metadata,
                       AuditContext context) {
        AuditEvent event = seal(type, outcome, actorId, actorType, targetId, targetType,
                failureReason, metadata, context);
        if (DeferredAuditWrites.inTransaction() && (deferInTransaction || holdsChainHead())) {
            // TIC-184: never ask for a second connection while the caller holds
            // one. The row is written once the caller's transaction ends. After a
            // required row this holds whatever the setting says: the caller's own
            // transaction has the chain head locked, so a write made now, in a
            // transaction of its own, would wait for the caller for ever.
            deferredWrites.afterTransaction(() -> writeNow(event, type, outcome, actorId),
                    () -> dropped(type, outcome, actorId));
            return;
        }
        writeNow(event, type, outcome, actorId);
    }

    private void writeNow(AuditEvent event, AuditEventType type, String outcome, String actorId) {
        try {
            transactionTemplate.execute(status -> appendChained(event));
        } catch (RuntimeException ex) {
            // Don't propagate: a broken audit path must not break login.
            // Operators reading logs will see this marker and can pivot
            // to gateway access logs / OTel for reconstruction — and the
            // security.audit.write_failed counter pages them that it happened.
            log.error("AUDIT_WRITE_FAILED type={} outcome={} actorId={} reason={}",
                    type.name(), outcome, actorId, ex.getMessage(), ex);
            writeFailed(false);
        }
    }

    private void dropped(AuditEventType type, String outcome, String actorId) {
        log.error("AUDIT_WRITE_FAILED type={} outcome={} actorId={} reason=the deferred audit queue is full",
                type.name(), outcome, actorId);
        writeFailed(false);
    }

    /**
     * {@code audit.defer-in-transaction} (default true): write a best-effort
     * row after the caller's transaction instead of inside it (TIC-184). The
     * test and it profiles turn it off, so a test reads the row as soon as the
     * call returns.
     */
    @Value("${audit.defer-in-transaction:true}")
    void setDeferInTransaction(boolean deferInTransaction) {
        this.deferInTransaction = deferInTransaction;
    }

    @jakarta.annotation.PreDestroy
    void drainDeferredWrites() {
        deferredWrites.shutdown();
    }

    /**
     * Persist one SUCCESS row that the change it records cannot go ahead without
     * — the fail-CLOSED twin of {@link #recordSuccess}.
     *
     * <p>For the changes to who can do what ({@code USER_ROLES_CHANGED},
     * {@code ROLE_CREATED}, {@code ROLE_PERMISSIONS_CHANGED},
     * {@code ROLE_DELETED}): once roles are data, the audit chain is the only
     * record of who could do what and when, so a grant nobody can reconstruct is
     * worse than a grant refused. A failure throws
     * {@link com.innbucks.userservice.exception.AuditUnavailableException}
     * ({@code 503 audit_unavailable}) instead of being swallowed, and the
     * caller's transaction rolls back with it.
     *
     * <p><b>The row is written in the CALLER's transaction, on the connection the
     * caller already holds.</b> So it commits with the change it describes: there
     * is never a row for a change that rolled back, nor a change without its row.
     * It used to commit in a transaction of its own, which needed a second pooled
     * connection while the caller held its first. With no transaction open it
     * opens one.
     *
     * <p><b>Call it as the transaction's LAST statement.</b> It locks the chain
     * head until the caller commits, and every other audit row waits for that
     * lock, so nothing slow belongs after it, and no other row may be locked after
     * it: every transaction takes the chain head last, which is what keeps two of
     * them from waiting for each other. For the same reason the caller's own
     * pending changes are flushed here BEFORE the head is locked; a constraint
     * one of them breaks is the caller's error and reaches it as such, never as
     * {@code audit_unavailable}.
     */
    public void recordRequired(AuditEventType type,
                               String actorId,
                               String actorType,
                               String targetId,
                               String targetType,
                               Map<String, Object> metadata,
                               AuditContext context) {
        AuditEvent event = seal(type, OUTCOME_SUCCESS, actorId, actorType, targetId, targetType,
                null, metadata, context);
        if (DeferredAuditWrites.inTransaction()) {
            repository.flush();
            TransactionSynchronizationManager.registerSynchronization(new HoldsChainHead());
        }
        try {
            callersTransaction.executeWithoutResult(status -> {
                appendChained(event);
                // Now, not at the caller's commit: a row that cannot be written must
                // refuse the change here, as audit_unavailable.
                repository.flush();
            });
        } catch (RuntimeException ex) {
            log.error("AUDIT_WRITE_FAILED (required — the change is refused) type={} actorId={} reason={}",
                    type.name(), actorId, ex.getMessage(), ex);
            writeFailed(true);
            throw new com.innbucks.userservice.exception.AuditUnavailableException(ex);
        }
    }

    /**
     * Registered on a transaction that wrote a required row, which therefore holds
     * the chain head until it ends. Spring sets a transaction's synchronizations
     * aside while another one runs inside it, so this never marks an inner one.
     */
    private static final class HoldsChainHead implements TransactionSynchronization {
    }

    private static boolean holdsChainHead() {
        return TransactionSynchronizationManager.getSynchronizations().stream()
                .anyMatch(HoldsChainHead.class::isInstance);
    }

    private void writeFailed(boolean required) {
        if (securityMetrics == null) return;
        try {
            securityMetrics.auditWriteFailed(required);
        } catch (RuntimeException ignored) {
            // a metrics failure must never change the audit outcome
        }
    }

    private AuditEvent seal(AuditEventType type,
                            String outcome,
                            String actorId,
                            String actorType,
                            String targetId,
                            String targetType,
                            String failureReason,
                            Map<String, Object> metadata,
                            AuditContext context) {
        AuditEvent event = AuditEvent.builder()
                // Postgres keeps occurred_at to the MICROSECOND, and the JVM's clock
                // reads nanoseconds. Sealed at nanoseconds, a row read back can never
                // match its own HMAC, so every row looked tampered. Truncate first:
                // the sealed value is then exactly the stored one.
                .occurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS))
                .eventType(type.name())
                .outcome(outcome)
                .actorId(actorId)
                .actorType(actorType)
                .targetId(targetId)
                .targetType(targetType)
                .ipAddress(context == null ? null : context.ipAddress())
                .userAgent(truncate(context == null ? null : context.userAgent(), 512))
                .failureReason(truncate(failureReason, 255))
                .correlationId(truncate(MDC.get("correlationId"), 64)) // FC-95: never fail the row on it
                .metadata(serialiseMetadata(metadata))
                .build();
        // Tamper-evidence: seal the row with an HMAC over its immutable fields
        // before it is persisted (OWASP A09). See computeHmac / AuditIntegrityVerifier.
        event.setRowHmac(computeHmac(event));
        return event;
    }

    /**
     * Persist one already-sealed row as the next link in the hash-chain (OWASP
     * A09). Runs inside a transaction: the audit's own for a best-effort row, the
     * caller's for a required one.
     *
     * <p>Takes a {@code SELECT ... FOR UPDATE} on the single {@code audit_chain_head}
     * row FIRST, so concurrent audit writers serialise here and each appends to a
     * single, un-forked chain. Then it links this row to its predecessor —
     * {@code chain_hmac = HMAC(key, prev_chain_hmac || row_hmac)} — persists the
     * row, and advances the head. The lock is released when the transaction
     * commits. The head row is seeded by migration V32; the {@code orElseGet}
     * genesis fallback only fires if it is somehow absent (keeps a fresh/legacy
     * DB writable rather than wedging the audit path).
     */
    private AuditEvent appendChained(AuditEvent event) {
        AuditChainHead head = chainHeadRepository.lockHead()
                .orElseGet(() -> new AuditChainHead(1, null, null));
        String chainHmac = computeChainHmac(head.getChainHmac(), event.getRowHmac());
        event.setChainHmac(chainHmac);
        AuditEvent saved = repository.save(event);
        head.setChainHmac(chainHmac);
        head.setLastEventId(saved.getId());
        chainHeadRepository.save(head);
        return saved;
    }

    /** Convenience overload for success rows that need no failure_reason. */
    public void recordSuccess(AuditEventType type,
                              String actorId,
                              String actorType,
                              String targetId,
                              String targetType,
                              Map<String, Object> metadata,
                              AuditContext context) {
        record(type, OUTCOME_SUCCESS, actorId, actorType, targetId, targetType,
                null, metadata, context);
    }

    /** Convenience overload for failure rows that need a reason. */
    public void recordFailure(AuditEventType type,
                              String actorId,
                              String actorType,
                              String targetId,
                              String targetType,
                              String failureReason,
                              Map<String, Object> metadata,
                              AuditContext context) {
        record(type, OUTCOME_FAILURE, actorId, actorType, targetId, targetType,
                failureReason, metadata, context);
    }

    private String serialiseMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) return null;
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException ex) {
            // A serialisation failure shouldn't drop the row entirely —
            // record a marker so the rest of the audit data still
            // lands and operators know to investigate.
            log.warn("AUDIT_METADATA_SERIALISATION_FAILED keys={} reason={}",
                    metadata.keySet(), ex.getMessage());
            return "{\"_error\":\"metadata-serialisation-failed\"}";
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) return null;
        if (value.length() <= max) return value;
        return value.substring(0, max);
    }

    /**
     * HMAC-SHA256 over the row's immutable fields, hex-encoded (OWASP A09
     * tamper-evidence). Deterministic — the same row always yields the same tag,
     * so {@code AuditIntegrityVerifier} can recompute and compare to detect any
     * post-write modification. Fields are joined with the {@link #SEP} unit
     * separator so no value can forge a boundary. Excludes {@code id}
     * (DB-assigned) and {@code rowHmac} itself.
     */
    public String computeHmac(AuditEvent e) {
        return hmacHex(String.valueOf(e.getOccurredAt()) + canonicalAfterTime(e));
    }

    /**
     * True when {@code e}'s stored HMAC was sealed over an {@code occurred_at}
     * that Postgres then cut to the microsecond. Before the time was truncated
     * at write, the JVM sealed nanoseconds (e.g. {@code .868363512Z}) and the
     * column kept {@code .868363Z}; the nanoseconds are gone, so this tries each
     * time the stored one could have come from, within the driver's rounding
     * (500 ns either side, and up to 999 ns above it for a driver that truncates).
     *
     * <p>It still needs the key: only a row sealed by this service, with every
     * other field unchanged, can match. What it gives up is under a microsecond
     * of the timestamp, which no reader of an audit row can tell apart anyway.
     * Only a row whose stored time is a whole microsecond is tried, and each
     * try is one HMAC over a short string.
     */
    public boolean sealedBeforeMicrosecondTruncation(AuditEvent e) {
        String stored = e.getRowHmac();
        Instant at = e.getOccurredAt();
        if (stored == null || stored.isBlank() || at == null || at.getNano() % 1_000 != 0) {
            return false;
        }
        byte[] rest = canonicalAfterTime(e).getBytes(StandardCharsets.UTF_8);
        HexFormat hex = HexFormat.of();
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(hmacKey);
            for (long delta = -500; delta <= 999; delta++) {
                if (delta == 0) {
                    continue;                       // the exact time was already compared
                }
                mac.update(String.valueOf(at.plusNanos(delta)).getBytes(StandardCharsets.UTF_8));
                mac.update(rest);
                if (stored.equals(hex.formatHex(mac.doFinal()))) {
                    return true;
                }
            }
            return false;
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute audit HMAC", ex);
        }
    }

    /** Every sealed field after {@code occurred_at}, each preceded by {@link #SEP}. */
    private static String canonicalAfterTime(AuditEvent e) {
        return SEP + nz(e.getEventType()) + SEP
                + nz(e.getOutcome()) + SEP
                + nz(e.getActorId()) + SEP
                + nz(e.getActorType()) + SEP
                + nz(e.getTargetId()) + SEP
                + nz(e.getTargetType()) + SEP
                + nz(e.getIpAddress()) + SEP
                + nz(e.getUserAgent()) + SEP
                + nz(e.getFailureReason()) + SEP
                + nz(e.getCorrelationId()) + SEP
                + nz(e.getMetadata());
    }

    /**
     * Chain link tag: {@code HMAC-SHA256(key, prev_chain_hmac || row_hmac)},
     * hex-encoded (OWASP A09 deletion/reorder-evidence). Binding each row to its
     * predecessor's chain tag makes any deletion, reordering, or tail-truncation
     * break the link at the next surviving row — and the attacker can't repair
     * the downstream chain without the HMAC key. {@code prevChainHmac} is null
     * for the genesis row (first ever chained write). Uses the {@link #SEP} unit
     * separator so the two hex fields can't forge a boundary.
     */
    public String computeChainHmac(String prevChainHmac, String rowHmac) {
        return hmacHex(nz(prevChainHmac) + SEP + nz(rowHmac));
    }

    private String hmacHex(String canonical) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(hmacKey);
            byte[] tag = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(tag);
        } catch (GeneralSecurityException ex) {
            // HmacSHA256 is a JCE standard algorithm — always present. A failure
            // here is unrecoverable and must not silently persist an unsealed row.
            throw new IllegalStateException("Failed to compute audit HMAC", ex);
        }
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }
}
