package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.entity.CategoryColoursConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * An event's seating plan (TIC-6, V38): the approved layout version its
 * tickets are sold on. One per event, a one-off event or a series date (a
 * series template's plan is copied onto each date). Its blocks are
 * {@link SeatingPlanBlock}s; {@code revision} goes up by one at every change,
 * so a client saves only over the plan it last read.
 */
@Entity
@Table(name = "seating_plans")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatingPlan {

    @Id
    private UUID id;

    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;

    @Column(name = "layout_version_id", nullable = false)
    private UUID layoutVersionId;

    @Column(nullable = false)
    private long revision;

    /** The series template it was copied from, for a series date. */
    @Column(name = "copied_from_event_id")
    private UUID copiedFromEventId;

    /** A series date's plan someone changed since it was copied: "apply to dates" keeps it. */
    @Column(name = "own_edits", nullable = false)
    private boolean ownEdits;

    /** DRAFT until published (TIC-37, V40): buyers see and book only a PUBLISHED plan. */
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(nullable = false, length = 16)
    @Builder.Default
    private SeatingPlanStatus status = SeatingPlanStatus.DRAFT;

    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    @Column(name = "published_by", length = 254)
    private String publishedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "created_by", updatable = false)
    private String createdBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "updated_by")
    private String updatedBy;

    /**
     * A colour per ticket type on the plan, {@code #rrggbb} (TIC-133, V44): the
     * one colour every app draws that ticket type in. Display only; never empty
     * of a ticket type the plan no longer sells.
     */
    @Convert(converter = CategoryColoursConverter.class)
    @Column(name = "category_colours")
    @Builder.Default
    private Map<UUID, String> categoryColours = Map.of();

    /**
     * The event's own features on its map (TIC-141, V48): this show's stage,
     * screens and the like, drawn with the layout's own. Display only; empty
     * when none.
     */
    @Convert(converter = com.innbucks.bookingservice.entity.PlanFeaturesConverter.class)
    @Column(name = "features")
    @Builder.Default
    private List<PlanFeature> features = List.of();
}
