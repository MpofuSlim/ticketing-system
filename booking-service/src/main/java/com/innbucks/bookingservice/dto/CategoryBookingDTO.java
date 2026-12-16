package com.innbucks.bookingservice.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.innbucks.bookingservice.entity.Booking;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

// One row per booked seat in a given category. Returned by
// GET /bookings/by-category/{id} for cross-service analytics. Includes both
// booking-level fields (who, when, status) and seat-level fields
// (seatId, ticketNumber) so the consumer can build a full picture.
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CategoryBookingDTO {

    private UUID bookingId;
    /**
     * This ticket's own id: the key for {@code PUT /bookings/{bookingId}/items/{bookingItemId}/attendee},
     * which replaces editing by ticket number (a masked number cannot address a ticket).
     */
    private UUID bookingItemId;
    private String userEmail;
    /**
     * The PURCHASER's full name (V22) — who paid for the booking this ticket
     * belongs to. Null on bookings that pre-date the column.
     */
    private String customerName;
    /**
     * The purchaser's phone number, as captured on the booking. Surfaced so an
     * organizer can actually contact the buyer from the bookings report —
     * guest checkouts frequently have no {@code userEmail}, which left the
     * report with no way to identify a customer at all.
     *
     * <p>PII: the endpoints returning this are authenticated and scoped to the
     * requesting organizer's OWN events (SUPER_ADMIN excepted), so the number
     * only ever reaches the merchant whose customer it is. Never log it — the
     * service logs ids only, and {@code MsisdnMasking} exists for anywhere it
     * must appear in a log line.
     */
    private String phoneNumber;
    private UUID eventId;
    private Booking.BookingStatus status;
    private String confirmationNumber;
    private UUID seatId;
    private UUID categoryId;
    private String categoryName;
    private String rowLabel;
    private Integer seatNumber;
    /**
     * The gate credential, always masked ({@code 20261030-*****-**7CB}): this
     * list is read by organizers and staff, never by the ticket's holder.
     */
    private String ticketNumber;
    private BigDecimal priceAtBooking;
    /** The currency of priceAtBooking and discountAmount: the booking's, USD or ZWG (TIC-180). */
    private String currency;
    /** The price tier the ticket was sold at; absent at the full price. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String priceTierName;

    /** The fare the ticket was bought at (TIC-75): CHILD, CONCESSION, DISABILITY or INFANT; absent at the standard fare. */
    @io.swagger.v3.oas.annotations.media.Schema(example = "CHILD", nullable = true,
            description = "The fare this ticket was bought at: CHILD, CONCESSION, DISABILITY or INFANT (an infant on "
                    + "a lap: free, no seat). Absent at the standard fare.")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String fareType;

    /** The fare's name as the organizer wrote it, e.g. "Child"; absent at the standard fare. */
    @io.swagger.v3.oas.annotations.media.Schema(example = "Child", nullable = true,
            description = "The fare's name as the organizer wrote it. Absent at the standard fare.")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String fareName;
    /** The promo code's discount on this ticket (V27); priceAtBooking is after it. Absent when none. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private BigDecimal discountAmount;
    /**
     * The promo code that discounted THIS ticket (V27), e.g. {@code FIRST50}.
     * Present exactly when the ticket carries a discount: a code limited to
     * other categories is not shown on a ticket it did not reduce.
     */
    @io.swagger.v3.oas.annotations.media.Schema(example = "FIRST50", nullable = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String promoCode;
    /**
     * What the ticket cost before the promo code: {@code priceAtBooking + discountAmount}
     * (the price tier's price when sold at a tier, else the full price). Present with
     * {@link #promoCode}, so a guest list can show "$10.00, FIRST50 −$8.00, paid $2.00"
     * without adding money up on the client.
     */
    @io.swagger.v3.oas.annotations.media.Schema(example = "10.00", nullable = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private BigDecimal priceBeforeDiscount;
    /**
     * How the booking this ticket belongs to was paid (V29): INNBUCKS,
     * ECOCASH or CARD (a ZimSwitch-enabled bank card), from the rail
     * payment-service recorded at confirm. Absent when not recorded: an
     * unpaid booking, or one confirmed before V29 that the backfill did not
     * reach. A rail added later appears under its own name.
     */
    @io.swagger.v3.oas.annotations.media.Schema(example = "ECOCASH", nullable = true,
            allowableValues = {"INNBUCKS", "ECOCASH", "CARD", "PAYNOW_CARD", "ONEMONEY", "OMARI"})
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String paymentMethod;
    /** {@link #paymentMethod} in words, ready to print: "InnBucks", "EcoCash" or "Bank card (ZimSwitch)". */
    @io.swagger.v3.oas.annotations.media.Schema(example = "EcoCash", nullable = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String paymentMethodLabel;
    /**
     * Named attendee for THIS ticket (V22), when the purchaser gave one; null
     * = the purchaser's own ticket. This is the "who is actually coming"
     * answer: one row per ticket, so a 3-ticket booking with two named guests
     * yields three rows — one with no attendee (the buyer) and two named.
     * Contact fields follow the same organizer-scoped PII rule as
     * {@link #phoneNumber}.
     */
    private String attendeeName;
    private String attendeeEmail;
    private String attendeePhone;

    // The terms version the buyer accepted and when (V32): the same for every
    // ticket of a booking; null when the event had no terms.
    private Integer termsVersion;
    private LocalDateTime termsAcceptedAt;

    // This ticket's answers to the booking questions (V32), label and type as
    // answered. [] when none, and once deleted (90 days after the event ends).
    private java.util.List<BookingAnswerDTO> answers;

    // Add-ons bought with this ticket (V33), as bought; [] when none.
    private java.util.List<BookingAddOnDTO> addOns;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Box office (V35): the organiser account that sold this ticket's booking for cash. Absent on online sales.", example = "organizer@example.com")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String soldBy;

    @io.swagger.v3.oas.annotations.media.Schema(description = "The ticket's assigned number (bib or seat), given when it is paid for. Absent when it has none.", example = "T014")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String assignedNumber;

    @io.swagger.v3.oas.annotations.media.Schema(description = "What the number is called, e.g. Bib, Seat, Table. Absent when the ticket has no number.", example = "Bib")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String numberLabel;
    /**
     * Convenience: {@code attendeeName} when set, else {@code customerName} —
     * the name to print on a guest list without the consumer re-deriving it.
     */
    private String holderName;
    private LocalDateTime bookedAt;
    private LocalDateTime updatedAt;
    // For PENDING bookings: the instant the seat hold lapses. Null for
    // CONFIRMED (paid) and CANCELLED bookings.
    private LocalDateTime expiresAt;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-40): the seat or unit this ticket holds, as section:row:seat or section:unit. Absent on a ticket sold by count (standing or unreserved seating) and on every other event.", example = "N1:A:12")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String seatKey;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-40): the map section the ticket is in.", example = "N1")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String seatSection;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-40): where the ticket sits, in words, as the ticket prints it.", example = "Section N1, Row A, Seat 12")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String seatLabel;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-43): the gates that serve the ticket's section, as the map named them when it was sold. Absent when the map names none.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private java.util.List<SeatingGateDTO> seatGates;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-43): the gates in words, as the ticket prints them. Absent when the map names none.", example = "North Gate or Gate 3")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String gateLabel;
}
