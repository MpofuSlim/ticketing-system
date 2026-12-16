package com.innbucks.bookingservice.refund;

import com.innbucks.bookingservice.entity.Booking;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Writes what a buyer is owed (V37, TIC-58). Called in the caller's
 * transaction while it holds the booking's row lock, so two paths can never
 * both record one booking (and {@code uq_booking_refunds_booking} backs that).
 *
 * <p>The amount is the MONEY the buyer paid: {@code cash_amount} when the
 * confirm recorded one, else {@code total_amount}. Loyalty points they paid
 * with are kept beside it ({@code points_used}) to be given back. Box office
 * cash is the organizer's to hand back ({@link BookingRefund.RefundedBy#ORGANIZER});
 * every online payment sits in InnBucks' account
 * ({@link BookingRefund.RefundedBy#INNBUCKS}).
 */
@Component
public class RefundRecorder {

    private final BookingRefundRepository refunds;
    private final String currency;

    public RefundRecorder(BookingRefundRepository refunds,
                          @Value("${innbucks.currency:USD}") String currency) {
        this.refunds = refunds;
        this.currency = currency == null || currency.isBlank() ? "USD" : currency.trim().toUpperCase();
    }

    /**
     * The booking's refund: the one already recorded, else a new one. Null
     * when nothing was paid (a free ticket), so nothing is owed.
     */
    public BookingRefund record(Booking booking, BookingRefund.Reason reason, String eventTitle, String actor) {
        BookingRefund existing = refunds.findByBookingId(booking.getId()).orElse(null);
        if (existing != null) {
            return existing;
        }
        BigDecimal amount = amountPaid(booking);
        BigDecimal points = booking.getPointsUsed();
        boolean pointsPaid = points != null && points.signum() > 0;
        if (amount.signum() <= 0 && !pointsPaid) {
            return null;
        }
        BookingRefund refund = BookingRefund.builder()
                .id(UUID.randomUUID())
                .bookingId(booking.getId())
                .eventId(booking.getEventId())
                .organizerUuid(booking.getTenantUserUuid())
                .eventTitle(clip(eventTitle, 255))
                .confirmationNumber(booking.getConfirmationNumber())
                .amount(amount)
                // Refunded in the currency paid (TIC-180): the booking's own.
                .currency(booking.currencyOr(currency))
                .pointsUsed(pointsPaid ? points : null)
                .paymentRail(booking.getPaymentRail())
                .reason(reason)
                .refundedBy(refundedBy(booking))
                .status(BookingRefund.Status.OWED)
                .createdAt(LocalDateTime.now(ZoneOffset.UTC))
                .createdBy(clip(actor, 254))
                .build();
        return refunds.save(refund);
    }

    /** The booking's refund, or null. */
    public BookingRefund find(UUID bookingId) {
        return refunds.findByBookingId(bookingId).orElse(null);
    }

    public boolean exists(UUID bookingId) {
        return refunds.existsByBookingId(bookingId);
    }

    /** The money paid: the confirm's cash amount when it recorded one, else the total. */
    public static BigDecimal amountPaid(Booking booking) {
        BigDecimal amount = booking.getCashAmount() != null ? booking.getCashAmount() : booking.getTotalAmount();
        return amount == null ? BigDecimal.ZERO : amount;
    }

    /** Box office cash is the organizer's to hand back; everything else is in InnBucks' account. */
    public static BookingRefund.RefundedBy refundedBy(Booking booking) {
        return "CASH".equalsIgnoreCase(booking.getPaymentRail())
                ? BookingRefund.RefundedBy.ORGANIZER : BookingRefund.RefundedBy.INNBUCKS;
    }

    /** The cell's currency: what a booking made before V50 (no currency stored) is in. */
    public String currency() {
        return currency;
    }

    /** The currency {@code booking} was paid in, so refunded in: its own, else the cell's. */
    public String currencyOf(Booking booking) {
        return booking.currencyOr(currency);
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
