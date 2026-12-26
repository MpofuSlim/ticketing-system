package com.innbucks.seatservice.service;

import com.innbucks.seatservice.client.BookingServiceClient;
import com.innbucks.seatservice.client.EventServiceClient;
import com.innbucks.seatservice.dto.CategoryBookingDTO;
import com.innbucks.seatservice.dto.EventAnalyticsDTO;
import com.innbucks.seatservice.entity.SeatCategory;
import com.innbucks.seatservice.repository.SeatCategoryRepository;
import com.innbucks.seatservice.repository.SeatRepository;
import com.innbucks.seatservice.testsupport.TicketTypes;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * TIC-180 part 3: a booking paid in ZWG carries ZWG prices, so the analytics
 * revenue figures count only the cell currency's (USD) bookings and list the
 * ZWG revenue apart, never adding it to USD. A USD-only event reads as before.
 */
class SeatCategoryAnalyticsCurrencyTest {

    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID VIP = UUID.randomUUID();
    private static final UUID GA = UUID.randomUUID();

    private final SeatCategoryRepository categories = mock(SeatCategoryRepository.class);
    private final SeatRepository seats = mock(SeatRepository.class);
    private final BookingServiceClient bookings = mock(BookingServiceClient.class);

    @SuppressWarnings("unchecked")
    private SeatCategoryAnalyticsService service() {
        return new SeatCategoryAnalyticsService(categories, seats, bookings, mock(ObjectProvider.class));
    }

    private static SeatCategory category(UUID id, String name, String price) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        return SeatCategory.builder().id(id).eventId(EVENT).name(name).price(new BigDecimal(price))
                .totalSeats(10).availableSeats(10).deleted(false).createdAt(now).updatedAt(now).build();
    }

    private static CategoryBookingDTO ticket(UUID category, CategoryBookingDTO.BookingStatus status, String price,
                                             String currency) {
        return CategoryBookingDTO.builder().bookingId(UUID.randomUUID()).eventId(EVENT).categoryId(category)
                .status(status).seatId(UUID.randomUUID()).priceAtBooking(new BigDecimal(price))
                .bookedAt(LocalDateTime.now(ZoneOffset.UTC)).currency(currency).build();
    }

    @Test
    void zwgRevenue_isListedApart_andNeverAddedToUsd() {
        when(categories.findByEventIdAndDeletedFalse(EVENT)).thenReturn(List.of(
                category(VIP, "VIP", "100.00"), category(GA, "GA", "50.00")));
        when(bookings.fetchTicketTypes(eq(EVENT), anyInt(), anyInt(), any())).thenAnswer(TicketTypes.of(
                ticket(VIP, CategoryBookingDTO.BookingStatus.CONFIRMED, "100.00", "USD"),
                ticket(VIP, CategoryBookingDTO.BookingStatus.CONFIRMED, "100.00", null),   // pre-V50: USD
                ticket(VIP, CategoryBookingDTO.BookingStatus.CONFIRMED, "3040.00", "ZWG"),
                ticket(VIP, CategoryBookingDTO.BookingStatus.PENDING, "3040.00", "ZWG"),
                ticket(GA, CategoryBookingDTO.BookingStatus.CONFIRMED, "1520.00", "ZWG"),
                ticket(GA, CategoryBookingDTO.BookingStatus.CANCELLED, "1520.00", "ZWG")));

        EventAnalyticsDTO result = service().getEventAnalytics(EVENT, null, "staff@example.com", true, 0, 20, null);

        EventAnalyticsDTO.BookingStats vip = result.getCategories().get(0).getBookings();
        assertThat(vip.getCurrency()).isEqualTo("USD");
        assertThat(vip.getPaidRevenue()).isEqualByComparingTo("200.00");
        assertThat(vip.getPendingRevenue()).isEqualByComparingTo("0.00");
        // Every booking still counts as a record.
        assertThat(vip.getPaidRecords()).isEqualTo(3);
        assertThat(vip.getOtherCurrencies()).singleElement().satisfies(z -> {
            assertThat(z.getCurrency()).isEqualTo("ZWG");
            assertThat(z.getPaidRecords()).isEqualTo(1);
            assertThat(z.getPaidRevenue()).isEqualByComparingTo("3040.00");
            assertThat(z.getPendingRecords()).isEqualTo(1);
            assertThat(z.getPendingRevenue()).isEqualByComparingTo("3040.00");
        });

        EventAnalyticsDTO.EventTotals totals = result.getTotals();
        assertThat(totals.getCurrency()).isEqualTo("USD");
        assertThat(totals.getPaidRevenue()).isEqualByComparingTo("200.00");
        assertThat(totals.getPendingRevenue()).isEqualByComparingTo("0.00");
        assertThat(totals.getOtherCurrencies()).singleElement().satisfies(z -> {
            assertThat(z.getCurrency()).isEqualTo("ZWG");
            assertThat(z.getPaidRevenue()).isEqualByComparingTo("4560.00");   // a cancelled one never counts
            assertThat(z.getPendingRevenue()).isEqualByComparingTo("3040.00");
            assertThat(z.getPaidRecords()).isEqualTo(2);
        });
    }

    @Test
    void aUsdOnlyEvent_readsAsBefore_withNoOtherCurrencies() {
        when(categories.findByEventIdAndDeletedFalse(EVENT)).thenReturn(List.of(category(VIP, "VIP", "100.00")));
        when(bookings.fetchTicketTypes(eq(EVENT), anyInt(), anyInt(), any())).thenAnswer(TicketTypes.of(
                ticket(VIP, CategoryBookingDTO.BookingStatus.CONFIRMED, "100.00", null),
                ticket(VIP, CategoryBookingDTO.BookingStatus.PENDING, "100.00", "USD")));

        EventAnalyticsDTO result = service().getEventAnalytics(EVENT, null, "staff@example.com", true, 0, 20, null);

        assertThat(result.getTotals().getPaidRevenue()).isEqualByComparingTo("100.00");
        assertThat(result.getTotals().getPendingRevenue()).isEqualByComparingTo("100.00");
        assertThat(result.getTotals().getOtherCurrencies()).isEmpty();
        assertThat(result.getCategories().get(0).getBookings().getOtherCurrencies()).isEmpty();
    }
}
