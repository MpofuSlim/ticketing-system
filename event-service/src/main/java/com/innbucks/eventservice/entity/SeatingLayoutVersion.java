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

import com.innbucks.eventservice.seating.LayoutContent;
import com.innbucks.eventservice.seating.LayoutContentCodec;
import com.innbucks.eventservice.seating.LayoutSummary;
import com.innbucks.eventservice.seating.LayoutValidator;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * One numbered version of a {@link SeatingLayout} (V28, TIC-1): the map
 * document and its counts, and where it stands in review (TIC-12).
 *
 * <p><b>An APPROVED version never changes and is never deleted</b>: the
 * database trigger {@code seating_layout_versions_guard} refuses it, whatever
 * the code does. That is what lets a seating plan pin one: the map an event
 * sells on stays the map it sells on. Changing an approved layout means a new
 * draft version. Only a DRAFT's document and image can be edited.
 *
 * <p>The document is written only through {@link #setContent}, which validates
 * it and takes the counts from it, so the counts always describe the document.
 */
@Entity
@Table(name = "seating_layout_versions")
@EntityListeners(AuditingEntityListener.class)
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatingLayoutVersion {

    /** Values are never removed: the column holds every one ever stored. */
    public enum Status {
        /** Being worked on: the only state whose document can change. */
        DRAFT,
        /** Waiting for InnBucks review (TIC-12). */
        SUBMITTED,
        /** Reviewed and accepted. Frozen for good. */
        APPROVED,
        /** Reviewed and refused, with a reason. Kept as history. */
        REJECTED
    }

    /** Assigned in code. */
    @Id
    @Column(name = "version_id")
    private UUID versionId;

    @Column(name = "layout_id", nullable = false, updatable = false)
    private UUID layoutId;

    /** 1, 2, 3… within its layout. */
    @Column(nullable = false, updatable = false)
    private int number;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    /** The layout document (LayoutContentCodec). Set it through {@link #setContent}. */
    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "schema_version", nullable = false)
    private int schemaVersion;

    @Column(name = "section_count", nullable = false)
    private int sectionCount;

    @Column(name = "seat_count", nullable = false)
    private int seatCount;

    @Column(name = "unit_count", nullable = false)
    private int unitCount;

    @Column(name = "standing_capacity", nullable = false)
    private int standingCapacity;

    @Column(name = "total_capacity", nullable = false)
    private int totalCapacity;

    /** The map image's storage key (TIC-2), with its pixel size; all three or none. */
    @Column(name = "image_key", length = 300)
    private String imageKey;

    @Column(name = "image_width")
    private Integer imageWidth;

    @Column(name = "image_height")
    private Integer imageHeight;

    @Column(name = "submitted_at")
    private LocalDateTime submittedAt;

    @Column(name = "submitted_by", length = 255)
    private String submittedBy;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    @Column(name = "decided_by", length = 255)
    private String decidedBy;

    @Column(name = "rejection_reason", length = 1000)
    private String rejectionReason;

    /** Optimistic lock: a save carries the revision it loaded (TIC-33). */
    @Version
    @Column(nullable = false)
    private Long revision;

    /**
     * Sets the document: validates it (a 400 listing every problem when it is
     * not a layout), stores it at the current schema version, and takes the
     * counts from it.
     */
    public void setContent(LayoutContent layout) {
        LayoutValidator.validate(layout);
        LayoutSummary summary = LayoutSummary.of(layout);
        this.content = LayoutContentCodec.write(layout);
        this.schemaVersion = LayoutContent.SCHEMA_VERSION;
        this.sectionCount = summary.sectionCount();
        this.seatCount = summary.seatCount();
        this.unitCount = summary.unitCount();
        this.standingCapacity = summary.standingCapacity();
        this.totalCapacity = summary.totalCapacity();
    }

    /** The stored document. */
    public LayoutContent layout() {
        return LayoutContentCodec.read(content);
    }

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
