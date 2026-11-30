package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.SeatingLayoutVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    /** The next number for a new version of this layout. */
    @Query("SELECT COALESCE(MAX(v.number), 0) + 1 FROM SeatingLayoutVersion v WHERE v.layoutId = :layoutId")
    int nextNumber(@Param("layoutId") UUID layoutId);
}
