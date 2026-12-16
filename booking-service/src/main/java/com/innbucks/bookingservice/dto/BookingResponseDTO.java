package com.innbucks.bookingservice.dto;

import com.innbucks.bookingservice.entity.Booking;
import lombok.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BookingResponseDTO {

    private UUID id;
    private String userEmail;
    // The purchaser's full name (V22). Null only on bookings that pre-date it.
    private String customerName;
    // Set from the JWT phoneNumber claim at booking time. May be null for
    // system users or older tokens that don't carry the claim.
    private String phoneNumber;
    private UUID eventId;
    private String confirmationNumber;
    private Booking.BookingStatus status;
    private BigDecimal totalAmount;
    // The currency of every amount on the booking (TIC-180): USD (the cell's)
    // or ZWG, fixed when the tickets were held. Never null in a response: a
    // booking made before it existed is in the cell's currency.
    @io.swagger.v3.oas.annotations.media.Schema(example = "USD",
            description = "The currency of totalAmount, discountAmount, addOnsAmount and every item's price: USD or ZWG.")
    private String currency;
    // Stable cross-service organizer identifier — mirrors events.tenant_user_uuid.
    // Captured at booking creation via EventLookupDTO; the loyalty attribution
    // key and the ticket-scan ownership pointer.
    private UUID tenantUserUuid;
    // The terms-and-conditions version the buyer accepted, and when (V32).
    // Both null when the event had no terms.
    @io.swagger.v3.oas.annotations.media.Schema(example = "2", nullable = true,
            description = "The event's terms version the buyer accepted; null when it had none.")
    private Integer termsVersion;
    @io.swagger.v3.oas.annotations.media.Schema(nullable = true, description = "When the terms were accepted.")
    private LocalDateTime termsAcceptedAt;
    // The add-ons' total (V33), already inside totalAmount; absent when none.
    @io.swagger.v3.oas.annotations.media.Schema(example = "15.00", nullable = true,
            description = "The add-ons' part of totalAmount; absent when the booking has none.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private BigDecimal addOnsAmount;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Box office (V35): the organiser account that sold this booking for cash. Organiser and staff views only; absent otherwise.", example = "organizer@example.com")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String soldBy;

    @io.swagger.v3.oas.annotations.media.Schema(description = "A voided cash sale (V35): who voided it. Organiser and staff views only.", example = "organizer@example.com")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String voidedBy;

    @io.swagger.v3.oas.annotations.media.Schema(description = "A voided cash sale (V35): when.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private java.time.LocalDateTime voidedAt;

    @io.swagger.v3.oas.annotations.media.Schema(description = "A voided cash sale (V35): the organiser's reason.", example = "Buyer changed their mind")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String voidReason;
    // Set after a confirm that included points. Null on PENDING/cancelled
    // bookings and pure-cash confirmations.
    private BigDecimal pointsUsed;
    // Set after confirm. Equals totalAmount on pure-cash, less than totalAmount
    // when points were used.
    private BigDecimal cashAmount;
    // The promo code the booking used (V27) and the discount it gave, already
    // taken off totalAmount. Absent when no code was used.
    @io.swagger.v3.oas.annotations.media.Schema(example = "EARLY10", nullable = true,
            description = "The promo code this booking used; absent when none.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String promoCode;
    @io.swagger.v3.oas.annotations.media.Schema(example = "20.00", nullable = true,
            description = "The promo code's discount on the whole booking, already taken off totalAmount; "
                    + "absent when no code was used.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private BigDecimal discountAmount;
    // How the booking was paid (V29), from the rail payment-service recorded
    // at confirm. Absent when not recorded (an unpaid booking, or one
    // confirmed before V29 that the backfill did not reach).
    @io.swagger.v3.oas.annotations.media.Schema(example = "ECOCASH", nullable = true,
            allowableValues = {"INNBUCKS", "ECOCASH", "CARD", "PAYNOW_CARD", "ONEMONEY", "OMARI"},
            description = "How the booking was paid: INNBUCKS (an InnBucks code), ECOCASH, CARD "
                    + "(a ZimSwitch-enabled bank card), or through Paynow: PAYNOW_CARD (a bank card on "
                    + "Paynow's page), ONEMONEY, OMARI. Absent when not recorded. A rail added later "
                    + "appears under its own name, so treat an unknown value as a label, not an error.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String paymentMethod;
    @io.swagger.v3.oas.annotations.media.Schema(example = "EcoCash", nullable = true,
            description = "paymentMethod in words, ready to print: \"InnBucks\", \"EcoCash\" or "
                    + "\"Bank card (ZimSwitch)\". Absent when not recorded.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String paymentMethodLabel;
    private List<BookingItemDTO> items; // each item has its own ticketNumber
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    // Set on PENDING bookings; the seat hold lapses at this instant and the
    // expiration scheduler will flip the booking to CANCELLED. Null after
    // the booking is paid (CONFIRMED) or once it's been cancelled.
    private LocalDateTime expiresAt;

    /**
     * The key of this booking's public pages (V31): poll
     * {@code GET /bookings/view/{viewToken}} after checkout, and link the
     * buyer's ticket page at {@code /bookings/view/{viewToken}/tickets}. Only
     * on the create response and on the buyer's own list
     * ({@code GET /bookings/my}); absent everywhere else, staff reads and
     * service-to-service answers included. Treat it like the tickets it opens:
     * never log it, never put it where anyone but the buyer can read it.
     */
    @io.swagger.v3.oas.annotations.media.Schema(example = "3f9c2a7e1b4d4e8fa0c6d2b9e5f71a34", nullable = true,
            description = "The buyer's link token: poll GET /bookings/view/{viewToken}. Only on the create "
                    + "response and GET /bookings/my.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String viewToken;
}
