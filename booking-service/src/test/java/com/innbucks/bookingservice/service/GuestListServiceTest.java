package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.config.MarketTimeZone;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.repository.GuestListRows;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** What is refused before a guest is read; the lists themselves are {@link GuestListPostgresIT}'s. */
class GuestListServiceTest {

    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID TICKET_TYPE = UUID.randomUUID();
    private static final UUID STRANGER = UUID.randomUUID();

    private final GuestListRows rows = mock(GuestListRows.class);
    private final BookingService bookings = mock(BookingService.class);
    private final GuestListService guestList = new GuestListService(rows, bookings, new MarketTimeZone("ZW"));

    @Test
    void anEventThatIsNotTheCallers_isRefusedBeforeAnythingIsRead() {
        doThrow(new AccessDeniedException("You do not own this event")).when(bookings)
                .requireEventOwnership(EVENT, STRANGER);

        for (ThrowingCallable read : List.<ThrowingCallable>of(
                () -> guestList.ofEvent(EVENT, STRANGER, false),
                () -> guestList.page(EVENT, null, STRANGER, false),
                () -> guestList.ticketTypes(EVENT, 0, 20, STRANGER, false),
                () -> guestList.requireOwner(EVENT, STRANGER, false))) {
            assertThatThrownBy(read).isInstanceOf(AccessDeniedException.class);
        }
        verifyNoInteractions(rows);

        when(rows.eventOf(TICKET_TYPE)).thenReturn(Optional.of(EVENT));
        assertThatThrownBy(() -> guestList.ofTicketType(TICKET_TYPE, STRANGER, false))
                .isInstanceOf(AccessDeniedException.class);
        verify(rows).eventOf(TICKET_TYPE);
        verifyNoMoreInteractions(rows);
    }

    @Test
    void moreTicketsThanAFileHolds_areRefused_neverCut() {
        when(rows.count(any())).thenReturn(100_001L);
        StringBuilder file = new StringBuilder();

        assertThatThrownBy(() -> guestList.writeCsv(EVENT, null, null, file))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getMessage()).isEqualTo("This export has 100,001 tickets and one file holds at most "
                            + "100,000. Choose one ticket type or one status.");
                    assertThat(e.data()).containsEntry("errorCode", "EXPORT_TOO_LARGE")
                            .containsEntry("tickets", 100_001L).containsEntry("maxTickets", 100_000);
                });
        assertThat(file).isEmpty();
        verify(rows).count(any());
        verifyNoMoreInteractions(rows);
    }
}
