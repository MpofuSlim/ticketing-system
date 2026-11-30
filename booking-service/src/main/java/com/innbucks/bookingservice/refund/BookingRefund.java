package com.innbucks.bookingservice.refund;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * What one buyer is owed (V37, TIC-58): written once, when a booking of a
 * cancelled event is cancelled, when a buyer takes the refund a postponement
 * offered, or when a payment lands after the event was cancelled. TIC-58
 * writes it {@link Status#OWED}; paying it out is TIC-59, which adds its own
 * statuses. One row per booking ({@code uq_booking_refunds_booking}).
 */
@Entity
@Table(name = "booking_refunds")
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BookingRefund {

    /** Why the money is owed. */
    public enum Reason { EVENT_CANCELLED, EVENT_POSTPONED, PAID_AFTER_CANCEL }

    /** Who pays it back: InnBucks holds every online payment; the organizer holds box office cash. */
    public enum RefundedBy { INNBUCKS, ORGANIZER }

    /** TIC-58 records; TIC-59 pays. */
    public enum Status { OWED }

    @Id
    private UUID id;

    @Column(name = "booking_id", nullable = false, updatable = false)
    private UUID bookingId;

    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;

    @Column(name = "organizer_uuid", updatable = false)
    private UUID organizerUuid;

    @Column(name = "event_title", length = 255, updatable = false)
    private String eventTitle;

    @Column(name = "confirmation_number", length = 64, updatable = false)
    private String confirmationNumber;

    @Column(nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(name = "points_used", precision = 18, scale = 4, updatable = false)
    private BigDecimal pointsUsed;

    @Column(name = "payment_rail", length = 32, updatable = false)
    private String paymentRail;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false)
    private Reason reason;

    @Enumerated(EnumType.STRING)
    @Column(name = "refunded_by", nullable = false, length = 16, updatable = false)
    private RefundedBy refundedBy;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "created_by", length = 254, updatable = false)
    private String createdBy;
}
