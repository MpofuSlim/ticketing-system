package com.innbucks.bookingservice.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * event-service's answer to "may this event be sold right now?"
 * ({@code GET /events/internal/sales-window}), asked before every booking.
 * {@code status} is one of the constants below; event-service answers an
 * unknown event with {@link #NOT_FOUND} rather than an error, so a null answer
 * here only ever means "could not ask".
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventSalesWindowDTO {

    public static final String ON_SALE = "ON_SALE";
    public static final String NOT_YET_ON_SALE = "NOT_YET_ON_SALE";
    /** Published and not over, but past its sales end (event-service V22). */
    public static final String SALES_CLOSED = "SALES_CLOSED";
    /** The organizer (or InnBucks) paused sales, or the event's series is paused (TIC-37). */
    public static final String SALES_PAUSED = "SALES_PAUSED";
    public static final String ENDED = "ENDED";
    public static final String NOT_PUBLISHED = "NOT_PUBLISHED";
    public static final String NOT_FOUND = "NOT_FOUND";
    /** The organizer cancelled the event (event-service V26, TIC-58): nothing more is sold. */
    public static final String CANCELLED = "CANCELLED";

    private UUID eventId;
    private String status;
    /** UTC, as event-service stores it. Null: no schedule. */
    private LocalDateTime salesStartDateTime;
    /** When sales close (UTC, event-service V22). Null: when the event ends. */
    private LocalDateTime salesEndDateTime;
    /** UTC. Null from an event-service older than V26. */
    private LocalDateTime startDateTime;
    private LocalDateTime endDateTime;
    /** When the event was cancelled (UTC, V26); null when it was not. */
    private LocalDateTime cancelledAt;
    /** When the event was last postponed (UTC, V26); null when never. */
    private LocalDateTime postponedAt;
    /** Until when a buyer who bought before the postponement may ask for a refund (UTC); null = none. */
    private LocalDateTime refundWindowUntil;
    private String title;
    private UUID tenantUserUuid;
    /** The terms version a buyer must accept now (event-service V16); null = no terms. */
    private Integer termsVersion;
    /** The questions each ticket is checked against; null or empty = none. */
    private java.util.List<BookingQuestionDTO> bookingQuestions;

    /**
     * The most tickets one buyer (one phone number) may hold or buy for the
     * event (event-service V34, TIC-53); null = no limit. Counted under the
     * buyer's lock in the claim, so it is exact.
     */
    private Integer maxTicketsPerPhone;

    /**
     * The on-sale queue's admission rate a minute (event-service V35, TIC-52);
     * null = no queue. When set, a booking needs the admission pass the queue
     * gave its buyer ({@code QueueService.requirePass}).
     */
    private Integer queueAdmitPerMinute;

    /**
     * Whether the event also sells in ZWG (event-service V36, TIC-180): null =
     * USD only, {@code OFFICIAL_RATE} (USD price x InnBucks' official rate) or
     * {@code OWN_PRICES} (each ticket type's own ZWG price). Read live before
     * every booking, never cached.
     */
    private String zwgPricing;
}
