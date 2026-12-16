package com.innbucks.eventservice.dto;

import com.innbucks.eventservice.entity.EventCategory;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "EventResponse", description = "Public event representation returned by this service.")
public class EventResponseDTO {

    @Schema(description = "Stable identifier for the event.")
    private UUID eventId;

    @Schema(example = "1", description = "1-based position of this event within the current /events/by-country response page. Not stored; null on other endpoints.")
    private Integer eventNo;

    @Schema(example = "8b3a9c0e-9d12-4a3c-9c8a-2a1f0bda1d3e", nullable = true,
            description = "Stable cross-service organizer identifier — equal to the owning " +
                          "organizer's `user_uuid`. The single owning-organizer pointer (the " +
                          "legacy email-based `tenantId` field was removed in V7). Null only on " +
                          "pre-V6 rows that the backfill runner hasn't caught up on yet.")
    private UUID tenantUserUuid;

    @Schema(description = "Owning organizer's business details (name, email, address), resolved from " +
            "user-service. Null when the organizer has no business profile or user-service is unavailable.")
    private OrganizerDTO organizer;

    @Schema(example = "Summer Concert")
    private String title;

    @Schema(example = "PINKRUN26", nullable = true,
            description = "Per-event settlement code (3-12 uppercase letters/digits) embedded in InnBucks " +
                          "payment references (`TKZ-<code>-<id>`) for bank-statement grouping. Auto-derived " +
                          "from the title at creation when not supplied; null on pre-existing events until set.")
    private String settlementCode;

    @Schema(description = "Optional longer description.")
    private String description;

    @Schema(example = "Harare Gardens")
    private String venue;

    @Schema(example = "Zimbabwe", description = "Country the event belongs to, derived from the organizer's JWT at creation.")
    private String country;

    @Schema(example = "CONCERT", description = "Category of the event.")
    private EventCategory category;

    @Schema(description = "Geographic coordinates of the venue (latitude/longitude in decimal degrees).")
    private LocationDTO location;

    @Schema(
            example = "/events/3fa85f64-5717-4562-b3fc-2c963f66afa6/banner",
            description = "Relative URL to fetch the banner image (null if no banner uploaded)."
    )
    private String bannerUrl;

    @Schema(
            example = "2026-06-15T19:00:00",
            description = "Event start timestamp (`yyyy-MM-ddTHH:mm:ss`) — full ISO-8601 datetime including the start time."
    )
    private LocalDateTime startDateTime;

    @Schema(
            example = "2026-06-15T22:00:00",
            description = "Event end timestamp (`yyyy-MM-ddTHH:mm:ss`) — full ISO-8601 datetime including the end time."
    )
    private LocalDateTime endDateTime;

    @Schema(example = "2026-11-14T10:00:00+02:00", nullable = true,
            description = "When ticket sales open. Null: on sale as soon as the event is published. A published "
                    + "event before this time is listed but cannot be booked (see salesStatus).")
    private LocalDateTime salesStartDateTime;

    @Schema(example = "2026-12-05T18:00:00+02:00", nullable = true,
            description = "When ticket sales close. Null: they close when the event ends. From this time the "
                    + "event is listed but cannot be booked (salesStatus SALES_CLOSED).")
    private LocalDateTime salesEndDateTime;

    @Schema(example = "NOT_YET_ON_SALE",
            description = "Whether tickets can be bought right now, worked out when this response was built. "
                    + "Show the Buy button only for ON_SALE; never work it out on the device.")
    private SalesStatus salesStatus;

    @Schema(example = "2", nullable = true,
            description = "The terms-and-conditions version a buyer must accept now (V16); null = no terms. "
                    + "Sent on every event response, lists included.")
    private Integer termsVersion;

    @Schema(example = "1. Entry fees are not refundable.\n2. Runners must collect their race pack in person with ID.",
            nullable = true,
            description = "The current terms text, plain text with line breaks. On GET /events/{id} and the "
                    + "create and update answers; null on every list (read the detail).")
    private String termsText;

    @Schema(nullable = true,
            description = "The questions asked for each ticket at checkout, in order (V16). [] when there are "
                    + "none. On GET /events/{id} only; null on lists and on the other answers.")
    private java.util.List<BookingQuestionDTO> bookingQuestions;

    @Schema(description = "Maximum venue capacity.")
    private Integer totalCapacity;

    @Schema(description = "Tickets still available for sale.")
    private Integer availableTickets;

    @Schema(description = "Whether the event is currently active (visible in /events/active and bookable).")
    private boolean active;

    @Schema(description = "Whether an admin has rejected this event. Rejected events never appear in " +
            "/events/active, /events/search or /events/by-country, and cannot be activated until an " +
            "admin approves them.")
    private boolean rejected;

    @Schema(nullable = true, description = "Where the event stands in review (V17). On the organizer's and "
            + "staff's views only; absent on every public view.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private ReviewStatus reviewStatus;

    @Schema(example = "2026-11-03T17:05:00+02:00", nullable = true,
            description = "When the organizer last submitted it for review. Organizer and staff views only.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDateTime submittedAt;

    @Schema(example = "2026-11-03T17:40:00+02:00", nullable = true,
            description = "When it was approved to go live. Organizer and staff views only.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDateTime approvedAt;

    @Schema(example = "The banner shows another organizer's logo. Please upload your own artwork.", nullable = true,
            description = "What staff said when they rejected it; present while rejectionReason applies "
                    + "(until it is resubmitted or approved). Organizer and staff views only.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String rejectionReason;

    @Schema(example = "2026-11-30T09:15:00+02:00", nullable = true,
            description = "When the organizer cancelled the event (TIC-58); absent when it was not cancelled. "
                    + "salesStatus is then CANCELLED: nothing is sold, and every booking is cancelled and refunded.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDateTime cancelledAt;

    @Schema(example = "The headline act is ill and the venue cannot offer another date.", nullable = true,
            description = "What the organizer told the buyers when they cancelled it; absent when not cancelled.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String cancellationReason;

    @Schema(example = "organizer@example.com", nullable = true,
            description = "Who cancelled it. Organizer and staff views only.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String cancelledBy;

    @Schema(example = "2026-12-01T10:00:00+02:00", nullable = true,
            description = "When ticket sales were paused (TIC-37); absent when they are not. salesStatus is then "
                    + "SALES_PAUSED: the event stays listed, tickets already sold stay valid, nothing new can be "
                    + "booked until sales resume.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDateTime salesPausedAt;

    @Schema(example = "We are adding more seats. Back on sale soon.", nullable = true,
            description = "What the organizer said when pausing sales; absent when none was given or not paused.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String salesPauseReason;

    @Schema(example = "true", nullable = true,
            description = "True when sales are paused because the whole series is paused; resume the series, not "
                    + "the date. Absent otherwise.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Boolean salesPausedWithSeries;

    @Schema(example = "4", nullable = true,
            description = "The most tickets one buyer may hold or buy for this event (TIC-53), counted by phone "
                    + "number and, when given, email, paid and unpaid together. Absent when there is no limit.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Integer maxTicketsPerPhone;

    @Schema(example = "OWN_PRICES", nullable = true,
            description = "Whether the event also sells in ZWG (TIC-180): OFFICIAL_RATE (the USD prices at "
                    + "InnBucks' official rate, fixed when the tickets are held) or OWN_PRICES (the organizer's own "
                    + "ZWG price per ticket type, `zwgPrice` on the seat category). Absent: USD only.",
            allowableValues = {"OFFICIAL_RATE", "OWN_PRICES"})
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String zwgPricing;

    @Schema(nullable = true, description = "The event's on-sale queue (TIC-52): join it at POST "
            + "/bookings/queue/{eventId} before booking. Absent when the event has no queue.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private QueueDTO queue;

    @Schema(example = "2026-11-30T09:15:00+02:00", nullable = true,
            description = "When the event was last postponed (TIC-58); absent when it never was. The event moved "
                    + "in place: startDateTime and endDateTime are the new times, and every ticket stays valid.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDateTime postponedAt;

    @Schema(example = "2026-12-05T19:00:00+02:00", nullable = true,
            description = "The start before the first postponement; absent when never postponed.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDateTime originalStartDateTime;

    @Schema(example = "2026-12-05T23:00:00+02:00", nullable = true,
            description = "The end before the first postponement; absent when never postponed.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDateTime originalEndDateTime;

    @Schema(example = "The venue flooded. Same line-up, same seats.", nullable = true,
            description = "What the organizer told the buyers when they postponed it; absent when none was given.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String postponementReason;

    @Schema(example = "2026-12-14T23:59:00+02:00", nullable = true,
            description = "Until when a buyer who bought before the postponement may ask for their money back "
                    + "(POST /bookings/{bookingId}/postponement-refund). Absent when the organizer offered no "
                    + "refunds, or the event was never postponed. Never after the new start.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDateTime refundWindowUntil;

    @Schema(description = "Creation timestamp (server time).")
    private LocalDateTime createdAt;

    @Schema(description = "Last update timestamp (server time).")
    private LocalDateTime updatedAt;

    @Schema(nullable = true, description = "Seat categories configured for this event, including sections, "
            + "section prices and price tiers. Filled by GET /events/{id} only; null on every list and on "
            + "the create / update / status-change responses.")
    private List<EventSeatCategoryResponseDTO> seatCategories;

    @Schema(nullable = true, description = "What the cheapest ticket costs if booked now, for cards and "
            + "filters (\"Early bird from 100.00\"). On every list and on GET /events/{id}; null when the event "
            + "has no seat category, when seat-service could not be asked, and on create / update / "
            + "status-change responses.")
    private EventPriceFromDTO priceFrom;

    @Schema(nullable = true, description = "TIC-45: the approved seating map version this event sells on, when its "
            + "seating plan is published; absent otherwise. When present, buyers can pick a section or a seat: read "
            + "GET /seating-plans/events/{eventId}/public and /availability. On every list and on GET /events/{id}. "
            + "Absent too when booking-service could not be asked just now (the page still serves).",
            example = "9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private UUID seatingMap;

    @Schema(nullable = true, description = "The recurring series this event belongs to (V24); absent on a one-off "
            + "event. Every date of a series carries the same id.",
            example = "5d0c6f1e-3b2a-4c8d-9e7f-1a2b3c4d5e6f")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private UUID seriesId;

    @Schema(nullable = true, description = "What the event is to its series: TEMPLATE (the series' set-up, only "
            + "ever seen by its organizer and staff), GENERATING (a date still being made) or READY (a date). "
            + "Absent on a one-off event.", example = "READY")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String seriesState;

    @Schema(nullable = true, description = "On the public event lists only (TIC-72), for a date of a series: how "
            + "many of the series' dates are on sale or coming up, this one included. The lists show a series "
            + "once, as its next date that matches the list's filters; GET /events/series/{seriesId}/dates lists "
            + "them all. Absent on a one-off event and on every other response.", example = "12")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Long seriesDateCount;

    @Schema(nullable = true, description = "On GET /events/{id} only (TIC-75): who counts as an infant on a lap "
            + "and as a child for this organizer's Infant and Child fares. The fares themselves are on each "
            + "seat category (`fares`). Shown to buyers; not checked at booking. Absent on the lists.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private FareAgeLimitsDTO fareAgeLimits;
}
