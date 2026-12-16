package com.innbucks.bookingservice.refund;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.repository.BookingItemRepository;
import com.innbucks.bookingservice.repository.BookingRepository;
import com.innbucks.bookingservice.repository.CategoryInventoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What the buyer's ticket page offers (TIC-128): the offer follows exactly the
 * refund's own rules, and the quiet variant never throws, so a page always
 * renders whatever event-service says or doesn't.
 */
class PostponementRefundOfferTest {

    private final UUID eventId = UUID.randomUUID();
    private EventServiceClient events;
    private PostponementRefundService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        events = mock(EventServiceClient.class);
        ObjectProvider<EventServiceClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(events);
        RefundRecorder recorder = new RefundRecorder(mock(BookingRefundRepository.class), "USD");
        service = new PostponementRefundService(mock(BookingRepository.class), mock(BookingItemRepository.class),
                recorder, mock(CategoryInventoryRepository.class), mock(ApplicationEventPublisher.class),
                provider, mock(PlatformTransactionManager.class), "token");
    }

    private Booking paid() {
        Booking b = new Booking();
        b.setId(UUID.randomUUID());
        b.setEventId(eventId);
        b.setStatus(Booking.BookingStatus.CONFIRMED);
        b.setTotalAmount(new BigDecimal("25.00"));
        b.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC).minusDays(3));
        b.setItems(List.of(new BookingItem()));
        return b;
    }

    private void window(LocalDateTime postponedAt, LocalDateTime refundUntil) {
        when(events.salesWindow(any(), anyString())).thenReturn(ApiResult.ok(EventSalesWindowDTO.builder()
                .eventId(eventId).status(EventSalesWindowDTO.ON_SALE).title("Jazz Night")
                .postponedAt(postponedAt).refundWindowUntil(refundUntil).build()));
    }

    @Test
    void insideTheWindow_offersWhatThePaidBuyerGetsBack() {
        LocalDateTime until = LocalDateTime.now(ZoneOffset.UTC).plusDays(5);
        window(LocalDateTime.now(ZoneOffset.UTC).minusHours(1), until);
        Booking b = paid();

        PostponementRefundService.Offer offer = service.offer(b);

        assertThat(offer.eventTitle()).isEqualTo("Jazz Night");
        assertThat(offer.refundUntilUtc()).isEqualTo(until);
        assertThat(offer.amount()).isEqualByComparingTo("25.00");
        assertThat(offer.currency()).isEqualTo("USD");
        assertThat(offer.organizerPays()).isFalse();
        assertThat(service.offerIfAvailable(b)).isPresent();

        b.setPaymentRail("CASH");
        assertThat(service.offer(b).organizerPays()).as("box office cash is the organiser's to hand back").isTrue();
    }

    @Test
    void aZwgBooking_isOfferedBackInZwg() {
        // TIC-180: a refund is in the currency paid.
        window(LocalDateTime.now(ZoneOffset.UTC).minusHours(1), LocalDateTime.now(ZoneOffset.UTC).plusDays(5));
        Booking b = paid();
        b.setCurrency("ZWG");
        b.setTotalAmount(new BigDecimal("670.00"));

        PostponementRefundService.Offer offer = service.offer(b);

        assertThat(offer.currency()).isEqualTo("ZWG");
        assertThat(offer.amount()).isEqualByComparingTo("670.00");
        assertThat(RefundWording.moneyBack(offer.amount(), offer.currency(), false, false)).contains("ZiG 670.00");
    }

    @Test
    void theOfferRefusesInTheRefundsOwnWords_andTheQuietOneIsEmpty() {
        window(LocalDateTime.now(ZoneOffset.UTC).minusDays(2), LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        Booking b = paid();

        assertThatThrownBy(() -> service.offer(b)).isInstanceOf(ApiProblemException.class)
                .satisfies(e -> assertThat(((ApiProblemException) e).getErrorCode())
                        .isEqualTo(PostponementRefundService.REFUND_WINDOW_CLOSED));
        assertThat(service.offerIfAvailable(b)).isEmpty();
    }

    @Test
    void whenEventServiceCantSay_orThrows_thePageSimplyOffersNothing() {
        when(events.salesWindow(any(), anyString())).thenReturn(ApiResult.ok(null));
        assertThat(service.offerIfAvailable(paid())).isEmpty();

        when(events.salesWindow(any(), anyString())).thenThrow(new IllegalStateException("boom"));
        assertThat(service.offerIfAvailable(paid())).isEmpty();
    }

    @Test
    void aScannedTicket_orABookingNotPaid_isNeverOffered_andEventServiceIsNotAsked() {
        Booking scanned = paid();
        BookingItem used = new BookingItem();
        used.setRedeemedAt(LocalDateTime.now(ZoneOffset.UTC));
        scanned.setItems(List.of(used));
        assertThat(service.offerIfAvailable(scanned)).isEmpty();

        Booking pending = paid();
        pending.setStatus(Booking.BookingStatus.PENDING);
        assertThat(service.offerIfAvailable(pending)).isEmpty();
        assertThat(service.offerIfAvailable(null)).isEmpty();

        verify(events, never()).salesWindow(any(), anyString());
    }
}
