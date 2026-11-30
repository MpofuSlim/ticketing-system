package com.innbucks.bookingservice.refund;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One row of the refunds-owed list (TIC-58): who is owed what, for which
 * event, and who pays it back. Staff see every organizer's; an organizer sees
 * their own events' (the cash they must hand back, and what will come off
 * their settlement).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "RefundOwed")
public class RefundOwedDTO {

    @Schema(example = "5b7c1e2a-9d3f-4a6b-8c7d-1e2f3a4b5c6d")
    private UUID refundId;

    @Schema(example = "0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b")
    private UUID eventId;

    @Schema(example = "Jazz Night")
    private String eventTitle;

    @Schema(example = "INN-20261130-4F2A9C", description = "The booking's reference, as the buyer knows it.")
    private String confirmationNumber;

    @Schema(example = "Tendai Moyo")
    private String buyerName;

    @Schema(example = "+263771234567")
    private String buyerPhone;

    @Schema(example = "tendai@example.com", nullable = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String buyerEmail;

    @Schema(example = "25.00", description = "The money to give back.")
    private BigDecimal amount;

    @Schema(example = "USD")
    private String currency;

    @Schema(example = "150.0000", nullable = true, description = "Loyalty points the buyer paid with, to give "
            + "back; absent when none.")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private BigDecimal pointsUsed;

    @Schema(example = "ECOCASH", nullable = true, description = "How the buyer paid, as payment-service names "
            + "the rail; CASH for a box office sale.")
    private String paymentRail;

    @Schema(example = "EcoCash", nullable = true)
    private String paymentMethodLabel;

    @Schema(example = "EVENT_CANCELLED", description = "EVENT_CANCELLED (the event was cancelled), "
            + "EVENT_POSTPONED (the buyer asked inside the postponement refund window) or PAID_AFTER_CANCEL "
            + "(a payment landed after the event was cancelled; no ticket was issued).")
    private BookingRefund.Reason reason;

    @Schema(example = "INNBUCKS", description = "INNBUCKS pays back every online payment; ORGANIZER hands back "
            + "box office cash.")
    private BookingRefund.RefundedBy refundedBy;

    @Schema(example = "OWED", description = "OWED: recorded, not paid yet. Paying refunds out is a later step.")
    private BookingRefund.Status status;

    @Schema(example = "2026-11-30T09:16:02+02:00")
    private LocalDateTime createdAt;
}
