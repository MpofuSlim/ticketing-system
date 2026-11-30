package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.util.SmsTextSanitizer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The postponement notice (TIC-58) names the new time and the refund deadline, and goes by SMS unchanged. */
class EventPostponedNoticeTest {

    @Test
    void withARefundWindow_saysUntilWhen_andHowToAsk() {
        String text = EventChangeNotificationService.BookingNotificationCopy.postponed("Jazz Night",
                "Sat 19 Dec 2026 at 19:00", "Mon 14 Dec 2026 at 09:15", "The venue flooded", "INN-1");

        assertThat(text).isEqualTo("InnBucks. Jazz Night has been postponed to Sat 19 Dec 2026 at 19.00. Your "
                + "tickets stay valid for the new date. The venue flooded. If you can't make it, you can get your "
                + "money back until Mon 14 Dec 2026 at 09.15. Open your booking in the InnBucks app, or the "
                + "ticket link we sent you, and choose Refund. Booking INN-1.");
        assertThat(SmsTextSanitizer.toGsmSafe(text)).isEqualTo(text);
    }

    @Test
    void withNoRefundWindow_offersNone() {
        String text = EventChangeNotificationService.BookingNotificationCopy.postponed("Jazz Night",
                "Sat 19 Dec 2026 at 19:00", null, null, "INN-1");

        assertThat(text).doesNotContain("money back").endsWith("Booking INN-1.");
        assertThat(SmsTextSanitizer.toGsmSafe(text)).isEqualTo(text);
    }
}
