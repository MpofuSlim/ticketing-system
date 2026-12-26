package com.innbucks.userservice.repository;

import com.innbucks.userservice.entity.AuditChainHead;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

/**
 * Access to the single {@code audit_chain_head} row (OWASP A09 hash-chaining).
 *
 * <p>{@link #lockHead()} issues a {@code SELECT ... FOR UPDATE} (pessimistic
 * write lock) on the head row so concurrent audit writes serialise their chain
 * appends — without this, two writers could read the same predecessor and fork
 * the chain, which would make a later deletion undetectable. Must be called
 * inside a transaction (it is — {@code AuditService} runs it under the
 * best-effort audit's own transaction, or under the caller's for a required row).
 * The row stays locked until that transaction ends, so it is always the LAST row
 * a transaction locks.
 */
public interface AuditChainHeadRepository extends JpaRepository<AuditChainHead, Integer> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from AuditChainHead h where h.id = 1")
    Optional<AuditChainHead> lockHead();
}
