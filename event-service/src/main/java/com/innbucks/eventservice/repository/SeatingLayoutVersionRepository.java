package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.SeatingLayoutVersion;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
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

    /**
     * Sets a draft's image (TIC-2). Native, so the version's {@code revision}
     * does not move: the image is not part of the map, and a client saving the
     * map with the revision it loaded must not be refused because an image
     * arrived in between. The caller holds the row lock.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE seating_layout_versions
               SET image_key = :key, image_width = :width, image_height = :height,
                   updated_at = :at, updated_by = :by
             WHERE version_id = :versionId AND status = 'DRAFT'""", nativeQuery = true)
    int setImage(@Param("versionId") UUID versionId, @Param("key") String key, @Param("width") int width,
                 @Param("height") int height, @Param("at") java.time.LocalDateTime at, @Param("by") String by);

    /** Removes a draft's image; its own statement because a null key binds untyped. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE seating_layout_versions
               SET image_key = NULL, image_width = NULL, image_height = NULL,
                   updated_at = :at, updated_by = :by
             WHERE version_id = :versionId AND status = 'DRAFT'""", nativeQuery = true)
    int clearImage(@Param("versionId") UUID versionId, @Param("at") java.time.LocalDateTime at,
                   @Param("by") String by);

    /** One version, locked, for a save or a delete: two saves of one draft queue. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT v FROM SeatingLayoutVersion v WHERE v.layoutId = :layoutId AND v.number = :number")
    Optional<SeatingLayoutVersion> lockByLayoutIdAndNumber(@Param("layoutId") UUID layoutId,
                                                           @Param("number") int number);

    /**
     * The versions waiting for review (TIC-12), oldest submission first, with
     * their layout, WITHOUT the map. A deleted layout's are left out.
     */
    @Query(value = "SELECT new com.innbucks.eventservice.repository.SeatingReviewRow("
            + "v.versionId, v.layoutId, v.number, v.sectionCount, v.seatCount, v.unitCount, v.standingCapacity,"
            + " v.totalCapacity, v.submittedAt, v.submittedBy, l.name, l.kind, l.venueId, l.ownerOrganizerUuid)"
            + " FROM SeatingLayoutVersion v, SeatingLayout l WHERE l.layoutId = v.layoutId"
            + " AND l.deletedAt IS NULL"
            + " AND v.status = com.innbucks.eventservice.entity.SeatingLayoutVersion.Status.SUBMITTED"
            + " ORDER BY v.submittedAt, v.versionId",
            countQuery = "SELECT COUNT(v) FROM SeatingLayoutVersion v, SeatingLayout l WHERE l.layoutId = v.layoutId"
                    + " AND l.deletedAt IS NULL"
                    + " AND v.status = com.innbucks.eventservice.entity.SeatingLayoutVersion.Status.SUBMITTED")
    Page<SeatingReviewRow> findReviewQueue(Pageable pageable);

    /** The next number for a new version of this layout. */
    @Query("SELECT COALESCE(MAX(v.number), 0) + 1 FROM SeatingLayoutVersion v WHERE v.layoutId = :layoutId")
    int nextNumber(@Param("layoutId") UUID layoutId);

    /**
     * Every version of these layouts WITHOUT its document, newest first within
     * each layout: a list of layouts never loads a map that can be megabytes.
     */
    @Query("SELECT new com.innbucks.eventservice.repository.SeatingLayoutVersionRow("
            + "v.versionId, v.layoutId, v.number, v.status, v.revision, v.schemaVersion, v.sectionCount,"
            + " v.seatCount, v.unitCount, v.standingCapacity, v.totalCapacity, v.submittedAt, v.submittedBy,"
            + " v.decidedAt, v.decidedBy, v.rejectionReason, v.createdAt, v.updatedAt,"
            + " v.imageKey, v.imageWidth, v.imageHeight)"
            + " FROM SeatingLayoutVersion v WHERE v.layoutId IN :layoutIds ORDER BY v.layoutId, v.number DESC")
    List<SeatingLayoutVersionRow> findRowsByLayoutIds(@Param("layoutIds") Collection<UUID> layoutIds);
}
