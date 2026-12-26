package com.innbucks.eventservice.entity;

import jakarta.persistence.*;
import lombok.*;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Entity
@EntityListeners(AuditingEntityListener.class)
// The legacy email-based tenant_id column and its (tenant_id, title, venue,
// start_date_time) unique constraint were dropped in V8 once the backfill of
// tenant_user_uuid completed. The duplicate-create guard now lives at the
// application layer
// (existsByTenantUserUuidAndTitleAndVenueAndStartDateTimeAndDeletedFalse).
@Table(name = "events")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Event {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID eventId;

    /**
     * Stable cross-service organizer reference. Matches {@code users.user_uuid}
     * in user-service. The sole identifier of the owning organizer now that the
     * email-as-tenant-id pattern has been removed (column tenant_id dropped in
     * V8). Set from the creating organizer's JWT on every INSERT; the backfill
     * has populated it on all legacy rows.
     */
    @Column(name = "tenant_user_uuid")
    private UUID tenantUserUuid;

    @Column(nullable = false)
    private String title;

    // Short settlement tag ([A-Z0-9]{3,12}) embedded by payment-service in every
    // InnBucks code-generation reference (TKZ-<CODE>-<shortId>) so the merchant
    // statement groups per event. Auto-derived from the title at creation when
    // not supplied; editable via PUT. Nullable for pre-existing events.
    @Column(name = "settlement_code", length = 12)
    private String settlementCode;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false)
    private String venue;

    // Country the event belongs to. Not chosen per-event in the request — it is
    // stamped from the creating organizer's JWT `country` claim so events are
    // categorized by the organizer's registered country.
    @Column(nullable = false)
    private String country;

    // length must match the VARCHAR the migrations maintain (V12 widened
    // 20 -> 30; the CHECK constraint chk_events_category pins the values).
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private EventCategory category;

    @Embedded
    private Location location;

    @Column(name = "start_date_time", nullable = false)
    private LocalDateTime startDateTime;

    @Column(name = "end_date_time", nullable = false)
    private LocalDateTime endDateTime;

    @Column(nullable = false)
    private Integer totalCapacity;

    @Column(nullable = false)
    private Integer availableTickets;

    // The banner itself is deliberately NOT mapped here: neither the bytes an
    // event may still hold (events.banner_image, up to 10 MB) nor the key of the
    // stored banner it shows (events.banner_key, V37). A @Basic(fetch = LAZY)
    // byte[] is only lazy with Hibernate bytecode enhancement, which this
    // service does not run, so it used to be selected by every query that loads
    // an Event, list pages included; and a stale save of a mapped key would put
    // an old banner back. Both are read and written only through
    // EventRepository's banner queries. Don't map them:
    // EventBannerNotMappedTest fails if a field is bound to either column.
    // The content type stays mapped: it is small, and bannerUrl is derived
    // from it.
    @Column(name = "banner_content_type")
    private String bannerContentType;

    @Version
    private Long version;

    @Column(nullable = false)
    private boolean deleted = false;

    // Whether the event is still bookable/visible. Flipped to false by the
    // tenant (or by a future scheduler) when the event ends.
    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;

    // Admin moderation flag, independent of `active`. A SUPER_ADMIN sets this
    // true via PUT /events/{id}/reject (which also flips active=false) to keep
    // an event out of every public bookable listing — /events/active,
    // /events/search, /events/by-country — while leaving it discoverable in the
    // inactive listing so an admin can later approve it. PUT /events/{id}/approve
    // clears it. activateEvent() refuses to publish while this is true, so the
    // invariant active=true => rejected=false always holds. Defaults false.
    @Column(nullable = false)
    @Builder.Default
    private boolean rejected = false;

    // When ticket sales open (UTC, V15). Null = on sale as soon as the event is
    // published. Visibility is still `active`/`rejected`: a published event
    // before this time is listed ("On sale from ...") but cannot be booked.
    // See SalesStatus for the one rule every reader applies.
    @Column(name = "sales_start_at")
    private LocalDateTime salesStartAt;

    // When ticket sales close (UTC, V22). Null = they close when the event
    // ends. After it the event is still listed (SALES_CLOSED) but cannot be
    // booked, and booking-service refuses to extend a hold for it. Always after
    // salesStartAt and no later than endDateTime (EventService.requireSalesWindow).
    @Column(name = "sales_end_at")
    private LocalDateTime salesEndAt;

    // The review step (V17). The status is derived from these and `rejected`,
    // never stored (ReviewStatus.of). approvedAt set = allowed to go live;
    // approvedBy null = went live without a review (step off, or live before
    // V17). rejectionReason = what staff told the organizer, kept until the
    // event is resubmitted or approved.
    @Column(name = "submitted_at")
    private LocalDateTime submittedAt;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "approved_by", length = 254)
    private String approvedBy;

    @Column(name = "rejection_reason", length = 1000)
    private String rejectionReason;

    // The terms-and-conditions version a buyer must accept now (V16); null =
    // no terms. The text of every version is in event_terms_versions.
    @Column(name = "terms_version")
    private Integer termsVersion;

    /**
     * The series this event belongs to (V24, TIC-70), or null for a one-off
     * event. Set together with {@link #seriesState} (a CHECK holds them as a
     * pair).
     */
    @Column(name = "series_id")
    private UUID seriesId;

    /**
     * {@link SeriesState#TEMPLATE}, {@link SeriesState#GENERATING} or
     * {@link SeriesState#READY} when {@link #seriesId} is set. A template and a
     * date still being made are never active (a CHECK refuses it) and are kept
     * out of every list; a READY date is an ordinary event.
     */
    @Column(name = "series_state", length = 16)
    private String seriesState;

    /**
     * When the date's series paused its sales (V25, TIC-71); null when it did
     * not. A pause moves {@link #salesEndAt} to that moment; resuming puts
     * {@link #seriesPausedSalesEndAt} back.
     */
    @Column(name = "series_paused_at")
    private LocalDateTime seriesPausedAt;

    /** The date's own sales end before its series paused it; null = none (sales ran to the end). */
    @Column(name = "series_paused_sales_end_at")
    private LocalDateTime seriesPausedSalesEndAt;

    /**
     * When its organizer (or InnBucks) paused ticket sales (V30, TIC-37); null
     * when they did not. While set, the event reads SALES_PAUSED: listed, its
     * tickets valid, no new booking. Resume clears all three.
     */
    @Column(name = "sales_paused_at")
    private LocalDateTime salesPausedAt;

    @Column(name = "sales_pause_reason", length = 500)
    private String salesPauseReason;

    @Column(name = "sales_paused_by", length = 254)
    private String salesPausedBy;

    /**
     * When the event was cancelled (V26, TIC-58); null = not cancelled. A
     * cancelled event is never active again (chk_events_cancelled_inactive):
     * it sells nothing, and booking-service cancels and refunds its bookings.
     * The row stays so buyers can still open it and see that it was cancelled.
     */
    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    @Column(name = "cancellation_reason", length = 1000)
    private String cancellationReason;

    @Column(name = "cancelled_by", length = 254)
    private String cancelledBy;

    /** The latest postponement (V26); null = never postponed. The event moved in place. */
    @Column(name = "postponed_at")
    private LocalDateTime postponedAt;

    /** The start and end before the FIRST postponement; later postponements leave them. */
    @Column(name = "original_start_date_time")
    private LocalDateTime originalStartDateTime;

    @Column(name = "original_end_date_time")
    private LocalDateTime originalEndDateTime;

    @Column(name = "postponement_reason", length = 1000)
    private String postponementReason;

    /**
     * The last moment a buyer who bought before the postponement may ask for
     * their money back (UTC); null = the organizer offered no refunds. Never
     * after the event's new start.
     */
    @Column(name = "refund_window_until")
    private LocalDateTime refundWindowUntil;

    /**
     * The schedule start a postponed series date was made for (V27, TIC-125);
     * null for every other event. The generator counts it as made, so the
     * start a date moved away from is never made again.
     */
    @Column(name = "series_slot_start")
    private LocalDateTime seriesSlotStart;

    /**
     * The most tickets one buyer may hold or buy for this event (V34,
     * TIC-53), counted by phone number and, when given, email; null = no
     * limit. Set by InnBucks staff for high-demand events only.
     */
    @Column(name = "max_tickets_per_phone")
    private Integer maxTicketsPerPhone;

    /**
     * Whether the event also sells in ZWG, and how its ZWG prices are set (V36,
     * TIC-180); null = USD only. Set by the organizer or InnBucks staff;
     * booking-service reads it live on every sale.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "zwg_pricing", length = 20)
    private ZwgPricing zwgPricing;

    /**
     * The event's on-sale queue (V35, TIC-52): how many buyers booking-service
     * lets through a minute; null = no queue. The queue opens when ticket
     * sales open ({@link #salesStartAt}). Set by InnBucks staff.
     */
    @Column(name = "queue_admit_per_minute")
    private Integer queueAdmitPerMinute;

    /** True once the event has been cancelled. */
    public boolean isCancelled() {
        return cancelledAt != null;
    }

    /**
     * Sales paused right now (TIC-37): by the event's own pause, or by its
     * series' pause (V25). The one test {@code SalesStatus.of} is given.
     */
    public boolean isSalesPaused() {
        return salesPausedAt != null || seriesPausedAt != null;
    }

    @Column(updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    /**
     * Stable {@code user_uuid} (or the JWT subject/email when a token carries no
     * uuid claim) of the principal that created this row — auto-stamped by JPA
     * auditing on INSERT, never updated. See {@code JpaAuditingConfig}. Null for
     * legacy rows and any system/unauthenticated write.
     */
    @CreatedBy
    @Column(name = "created_by", updatable = false, length = 255)
    private String createdBy;

    /** Principal that last updated this row, auto-stamped by JPA auditing on
     *  every UPDATE (and set equal to {@code createdBy} on INSERT). */
    @LastModifiedBy
    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    @PrePersist
    public void onCreate() {
        this.createdAt = LocalDateTime.now(ZoneOffset.UTC);
    }

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }
}
