package com.innbucks.bookingservice.messaging;

import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.refund.BookingRefund;
import com.innbucks.bookingservice.util.SmsTextSanitizer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The notices a buyer gets when their event is cancelled or they take a
 * postponement refund (TIC-58): they say how much comes back and from whom,
 * and go by SMS unchanged (no character the gateway refuses, no "$").
 */
class EventCancellationNoticeTest {

    private static Booking booking() {
        return Booking.builder().confirmationNumber("INN-20261130-4F2A9C").build();
    }

    private static BookingRefund refund(BookingRefund.RefundedBy by, String points) {
        return BookingRefund.builder().amount(new BigDecimal("25")).currency("USD").refundedBy(by)
                .pointsUsed(points == null ? null : new BigDecimal(points)).build();
    }

    @Test
    void aCancelledEvent_saysHowMuchComesBack_fromInnBucks() {
        String text = BookingCancelledNotificationListener.eventCancelledText(booking(), "Jazz Night: Live!",
                "The act is ill; sorry", refund(BookingRefund.RefundedBy.INNBUCKS, null));

        assertThat(text).contains("Jazz Night Live has been cancelled by the organiser")
                .contains("They said The act is ill sorry.")
                .contains("INN-20261130-4F2A9C")
                .contains("You will get USD 25.00 back")
                .doesNotContain("$");
        assertThat(SmsTextSanitizer.toGsmSafe(text)).isEqualTo(text);
    }

    @Test
    void boxOfficeCash_isCollectedFromTheOrganiser_andPointsComeBackToo() {
        String text = BookingCancelledNotificationListener.eventCancelledText(booking(), "Jazz Night", null,
                refund(BookingRefund.RefundedBy.ORGANIZER, "150"));

        assertThat(text).contains("please collect your USD 25.00 from the organiser")
                .contains("The points you paid with will be given back too.")
                .doesNotContain("They said");
        assertThat(SmsTextSanitizer.toGsmSafe(text)).isEqualTo(text);
    }

    @Test
    void aFreeTicket_saysNothingWasCharged() {
        String text = BookingCancelledNotificationListener.eventCancelledText(booking(), "Jazz Night", null, null);
        assertThat(text).endsWith("Nothing was charged for it.");
    }

    @Test
    void aPostponementRefund_confirmsWhatTheBuyerAskedFor() {
        String text = BookingCancelledNotificationListener.postponementRefundText(booking(), "Jazz Night",
                refund(BookingRefund.RefundedBy.INNBUCKS, null));

        assertThat(text).startsWith("InnBucks. Your booking INN-20261130-4F2A9C for Jazz Night is cancelled, as you asked")
                .contains("You will get USD 25.00 back");
        assertThat(SmsTextSanitizer.toGsmSafe(text)).isEqualTo(text);
    }
}
