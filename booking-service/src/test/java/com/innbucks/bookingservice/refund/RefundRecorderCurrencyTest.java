package com.innbucks.bookingservice.refund;

import com.innbucks.bookingservice.entity.Booking;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A refund owed is in the currency the booking was paid in (TIC-180), never just the cell's. */
class RefundRecorderCurrencyTest {

    private final BookingRefundRepository refunds = mock(BookingRefundRepository.class);
    private final RefundRecorder recorder = new RefundRecorder(refunds, "USD");

    private static Booking paid(String currency, String amount) {
        Booking b = Booking.builder().id(UUID.randomUUID()).eventId(UUID.randomUUID())
                .confirmationNumber("INN-20261216-ABCDEF").totalAmount(new BigDecimal(amount))
                .currency(currency).build();
        return b;
    }

    @Test
    void aZwgBooking_isOwedBackInZwg_andAnOldRowInTheCellsCurrency() {
        when(refunds.findByBookingId(any())).thenReturn(Optional.empty());
        when(refunds.save(any())).thenAnswer(call -> call.getArgument(0));

        BookingRefund zwg = recorder.record(paid("ZWG", "670.00"), BookingRefund.Reason.EVENT_CANCELLED,
                "Jazz Night", "system");
        assertThat(zwg.getCurrency()).isEqualTo("ZWG");
        assertThat(zwg.getAmount()).isEqualByComparingTo("670.00");

        BookingRefund old = recorder.record(paid(null, "25.00"), BookingRefund.Reason.EVENT_CANCELLED,
                "Jazz Night", "system");
        assertThat(old.getCurrency()).isEqualTo("USD");
        assertThat(recorder.currencyOf(paid("ZWG", "1.00"))).isEqualTo("ZWG");
    }
}
