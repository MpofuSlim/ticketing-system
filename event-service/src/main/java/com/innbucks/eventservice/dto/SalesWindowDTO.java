package com.innbucks.eventservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * booking-service's question before every sale: may this event be sold right
 * now? Always answered 200, an unknown event included ({@link #NOT_FOUND}), so
 * the caller's Feign fallback can only mean "could not ask" and is refused as
 * such (503), never read as a verdict.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "SalesWindow", description = "Whether an event can be sold right now (internal).")
public class SalesWindowDTO {

    /** {@link #status} of an event that does not exist or was deleted. */
    public static final String NOT_FOUND = "NOT_FOUND";

    private UUID eventId;

    @Schema(example = "ON_SALE",
            description = "ON_SALE, NOT_YET_ON_SALE, SALES_CLOSED, SALES_PAUSED, ENDED, NOT_PUBLISHED, CANCELLED or NOT_FOUND.")
    private String status;

    @Schema(nullable = true, description = "When sales open (UTC on this S2S path). Null: no schedule.")
    private LocalDateTime salesStartDateTime;

    @Schema(nullable = true, description = "When sales close (UTC on this S2S path, V22). Null: when the "
            + "event ends.")
    private LocalDateTime salesEndDateTime;

    @Schema(nullable = true, description = "The event's start (UTC). Null for NOT_FOUND.")
    private LocalDateTime startDateTime;

    @Schema(nullable = true)
    private LocalDateTime endDateTime;

    @Schema(nullable = true, description = "When the event was cancelled (V26, UTC); null when it was not.")
    private LocalDateTime cancelledAt;

    @Schema(nullable = true, description = "When the event was last postponed (V26, UTC); null when never.")
    private LocalDateTime postponedAt;

    @Schema(nullable = true, description = "Until when a buyer who bought before the postponement may ask for "
            + "a refund (UTC); null when no refund is offered.")
    private LocalDateTime refundWindowUntil;

    @Schema(nullable = true, description = "The event's title, for the messages booking-service sends.")
    private String title;

    @Schema(nullable = true, description = "The owning organizer, which booking-service stamps on the booking.")
    private UUID tenantUserUuid;

    @Schema(nullable = true, description = "The terms version a buyer must accept now (V16). Null: no terms.")
    private Integer termsVersion;

    @Schema(description = "The questions each ticket's answers are checked against (V16). [] when none; null "
            + "for NOT_FOUND.")
    private java.util.List<BookingQuestionDTO> bookingQuestions;

    @Schema(nullable = true, description = "The most tickets one buyer may hold or buy (V34, TIC-53), counted "
            + "by phone and, when given, email. Null: no limit.")
    private Integer maxTicketsPerPhone;

    @Schema(nullable = true, description = "How the event's ZWG prices are set (V36, TIC-180): OFFICIAL_RATE or "
            + "OWN_PRICES. Null: USD only.")
    private String zwgPricing;

    @Schema(nullable = true, description = "The on-sale queue's admission rate a minute (V35, TIC-52); a "
            + "booking needs an admission pass when set. Null: no queue.")
    private Integer queueAdmitPerMinute;
}
