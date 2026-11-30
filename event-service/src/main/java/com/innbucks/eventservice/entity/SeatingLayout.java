package com.innbucks.eventservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * One way of setting a venue out ("Football", "Concert, north stage"), or a
 * vehicle type (TIC-74). What it holds is in its numbered versions
 * ({@link SeatingLayoutVersion}); a seating plan is pinned to an approved one.
 * Owned by an organizer, or shared by InnBucks when {@code ownerOrganizerUuid}
 * is null.
 */
@Entity
@Table(name = "seating_layouts")
@EntityListeners(AuditingEntityListener.class)
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatingLayout {

    /** Values are never removed: the column holds every one ever stored. */
    public enum Kind {
        /** Belongs to a venue. */
        VENUE,
        /** A vehicle type's seat grid (TIC-74). Belongs to no venue. */
        VEHICLE
    }

    /** Assigned in code. */
    @Id
    @Column(name = "layout_id")
    private UUID layoutId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, updatable = false)
    private Kind kind;

    /** Required for a VENUE layout, absent for a VEHICLE one (the database checks it). */
    @Column(name = "venue_id", updatable = false)
    private UUID venueId;

    @Column(nullable = false, length = 120)
    private String name;

    /** The organizer who owns it; null = InnBucks' shared catalogue. */
    @Column(name = "owner_organizer_uuid")
    private UUID ownerOrganizerUuid;

    /** The version this layout was copied from (TIC-33). Provenance only. */
    @Column(name = "copied_from_version_id", updatable = false)
    private UUID copiedFromVersionId;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @Version
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @CreatedBy
    @Column(name = "created_by", updatable = false, length = 255)
    private String createdBy;

    @LastModifiedBy
    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    @PrePersist
    void onCreate() {
        this.createdAt = LocalDateTime.now(ZoneOffset.UTC);
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }
}
