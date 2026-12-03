package com.innbucks.bookingservice.service;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The words a buyer reads when an event's per-buyer limit refuses a booking (TIC-53), and the buyer lock key. */
class TicketLimitMessageTest {

    @Test
    void theMessage_saysWhatIsLeft() {
        assertThat(BookingService.ticketLimitMessage(4, 4)).isEqualTo("You can book at most 4 tickets for this event.");
        assertThat(BookingService.ticketLimitMessage(1, 1)).isEqualTo("You can book at most 1 ticket for this event.");
        assertThat(BookingService.ticketLimitMessage(4, 1)).isEqualTo(
                "You can book only 1 more ticket for this event with this phone number (the limit is 4 tickets).");
        assertThat(BookingService.ticketLimitMessage(4, 0)).isEqualTo(
                "This phone number already has the most tickets allowed for this event (4 tickets).");
    }

    @Test
    void theBuyerLock_isPerPhoneAndEvent_andApartFromTheAgentLock() {
        UUID event = UUID.randomUUID();
        assertThat(BookingService.buyerLockKey("+263771234567", event))
                .isEqualTo(BookingService.buyerLockKey("+263771234567", event))
                .isNotEqualTo(BookingService.buyerLockKey("+263771234568", event));
        assertThat(BookingService.BUYER_LOCK_NAMESPACE).isNotEqualTo(BookingService.AGENT_LOCK_NAMESPACE);
    }
}
