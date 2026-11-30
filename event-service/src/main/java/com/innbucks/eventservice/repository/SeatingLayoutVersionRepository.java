package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.SeatingLayoutVersion;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SeatingLayoutVersionRepository extends JpaRepository<SeatingLayoutVersion, UUID> {

    List<SeatingLayoutVersion> findByLayoutIdOrderByNumberDesc(UUID layoutId);

    /** The version being worked on (a draft, or one waiting for review), if any. At most one exists. */
    @Query("SELECT v FROM SeatingLayoutVersion v WHERE v.layoutId = :layoutId"
            + " AND v.status IN (com.innbucks.eventservice.entity.SeatingLayoutVersion.Status.DRAFT,"
            + " com.innbucks.eventservice.entity.SeatingLayoutVersion.Status.SUBMITTED)")
    Optional<SeatingLayoutVersion> findOpenVersion(@Param("layoutId") UUID layoutId);

    /** The newest approved version: what a new seating plan would pin. */
    Optional<SeatingLayoutVersion> findFirstByLayoutIdAndStatusOrderByNumberDesc(
            UUID layoutId, SeatingLayoutVersion.Status status);

    /** The newest version, whatever its status: what a new draft starts from. */
    Optional<SeatingLayoutVersion> findFirstByLayoutIdOrderByNumberDesc(UUID layoutId);

    Optional<SeatingLayoutVersion> findByLayoutIdAndNumber(UUID layoutId, int number);

    /** One version, locked, for a save or a delete: two saves of one draft queue. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT v FROM SeatingLayoutVersion v WHERE v.layoutId = :layoutId AND v.number = :number")
    Optional<SeatingLayoutVersion> lockByLayoutIdAndNumber(@Param("layoutId") UUID layoutId,
                                                           @Param("number") int number);

    /** The next number for a new version of this layout. */
    @Query("SELECT COALESCE(MAX(v.number), 0) + 1 FROM SeatingLayoutVersion v WHERE v.layoutId = :layoutId")
    int nextNumber(@Param("layoutId") UUID layoutId);

    /**
     * Every version of these layouts WITHOUT its document, newest first within
     * each layout: a list of layouts never loads a map that can be megabytes.
     */
    @Query("SELECT new com.innbucks.eventservice.repository.SeatingLayoutVersionRow("
            + "v.versionId, v.layoutId, v.number, v.status, v.revision, v.schemaVersion, v.sectionCount,"
            + " v.seatCount, v.unitCount, v.standingCapacity, v.totalCapacity, v.submittedAt, v.decidedAt,"
            + " v.rejectionReason, v.createdAt, v.updatedAt)"
            + " FROM SeatingLayoutVersion v WHERE v.layoutId IN :layoutIds ORDER BY v.layoutId, v.number DESC")
    List<SeatingLayoutVersionRow> findRowsByLayoutIds(@Param("layoutIds") Collection<UUID> layoutIds);
}
