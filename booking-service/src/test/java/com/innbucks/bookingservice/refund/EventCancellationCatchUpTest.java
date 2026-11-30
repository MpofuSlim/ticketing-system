package com.innbucks.bookingservice.refund;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CancelledEventDTO;
import com.innbucks.bookingservice.repository.BookingRepository;
import com.innbucks.bookingservice.repository.CategoryInventoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The cancellation job's catch-up read pages by (cancelledAt, eventId)
 * (TIC-125): the rest of a series cancelled at one instant can be more dates
 * than one page, and every one of them must be read, none twice.
 */
class EventCancellationCatchUpTest {

    private final EventCancellationRepository cancellations = mock(EventCancellationRepository.class);
    private final EventServiceClient client = mock(EventServiceClient.class);

    @SuppressWarnings("unchecked")
    private EventCancellationService service() {
        ObjectProvider<EventServiceClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(client);
        return new EventCancellationService(mock(BookingRepository.class), cancellations,
                mock(RefundRecorder.class), mock(CategoryInventoryRepository.class),
                mock(ApplicationEventPublisher.class), provider, mock(PlatformTransactionManager.class),
                "token", Duration.ofSeconds(40));
    }

    private static List<CancelledEventDTO> page(LocalDateTime at, int size) {
        List<CancelledEventDTO> rows = new ArrayList<>();
        IntStream.range(0, size).forEach(i -> rows.add(CancelledEventDTO.builder()
                .eventId(UUID.randomUUID()).cancelledAt(at).title("Friday Comedy Night")
                .startDateTime(at.plusDays(i + 1)).reason("Closing").build()));
        return rows;
    }

    private static ApiResult<List<CancelledEventDTO>> ok(List<CancelledEventDTO> rows) {
        return ApiResult.<List<CancelledEventDTO>>builder().code("200 OK").data(rows).build();
    }

    @Test
    void moreThanOnePageCancelledAtOneInstant_isReadToTheEnd_continuingAfterTheLastRow() {
        LocalDateTime at = LocalDateTime.of(2026, 11, 30, 9, 15);
        when(cancellations.findTopByOrderByCancelledAtDesc()).thenReturn(Optional.empty());
        List<CancelledEventDTO> first = page(at, EventCancellationService.CATCH_UP_PAGE);
        List<CancelledEventDTO> second = page(at, 3);
        CancelledEventDTO last = first.get(first.size() - 1);
        when(client.cancellations(anyString(), isNull(), anyInt(), eq("token"))).thenReturn(ok(first));
        when(client.cancellations(eq(at.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)), eq(last.getEventId()),
                anyInt(), eq("token"))).thenReturn(ok(second));

        service().catchUp();

        verify(cancellations, times(EventCancellationService.CATCH_UP_PAGE + 3))
                .insertIfAbsent(any(), any(), any(), any(), any(), any(), any());
        verify(client, times(2)).cancellations(anyString(), any(), anyInt(), anyString());
    }

    @Test
    void aShortPage_isTheLastOne() {
        when(cancellations.findTopByOrderByCancelledAtDesc()).thenReturn(Optional.empty());
        when(client.cancellations(anyString(), isNull(), anyInt(), anyString()))
                .thenReturn(ok(page(LocalDateTime.of(2026, 11, 30, 9, 15), 2)));

        service().catchUp();

        verify(client, times(1)).cancellations(anyString(), any(), anyInt(), anyString());
        verify(cancellations, times(2)).insertIfAbsent(any(), any(), any(), any(), any(), any(), any());
    }
}
