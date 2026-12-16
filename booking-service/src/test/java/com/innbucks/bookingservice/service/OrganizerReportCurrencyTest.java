package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.dto.BookingAddOnDTO;
import com.innbucks.bookingservice.dto.report.AddOnSalesDTO;
import com.innbucks.bookingservice.dto.report.BucketSize;
import com.innbucks.bookingservice.dto.report.CashUpReportDTO;
import com.innbucks.bookingservice.dto.report.CategoryRevenueDTO;
import com.innbucks.bookingservice.dto.report.CurrencyRevenueDTO;
import com.innbucks.bookingservice.dto.report.EventRevenueDTO;
import com.innbucks.bookingservice.dto.report.RevenueSummaryDTO;
import com.innbucks.bookingservice.dto.report.SalesBucketDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.repository.OrganizerReportRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * TIC-180 part 3: every organizer report groups money by the currency it was
 * paid in, and never adds ZWG to USD. A USD-only organizer reads exactly as
 * before, with {@code currency: USD} added; a booking made before V50 (no
 * currency of its own) is the cell's.
 */
class OrganizerReportCurrencyTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID VIP = UUID.randomUUID();
    private static final UUID PARKING = UUID.randomUUID();
    private static final LocalDate DAY = LocalDate.of(2026, 12, 10);
    private static final LocalDateTime T = DAY.atTime(12, 0);

    private final OrganizerReportRepository repo = mock(OrganizerReportRepository.class);
    private final OrganizerReportService service = new OrganizerReportService(repo, "USD");

    private static BookingItem ticket(String price) {
        return BookingItem.builder().id(UUID.randomUUID()).categoryId(VIP).categoryName("VIP")
                .priceAtBooking(new BigDecimal(price)).build();
    }

    private static BookingItem ticketWithParking(String price, String parking) {
        BookingItem item = ticket(price);
        item.setAddOns(List.of(BookingAddOnDTO.builder().addOnId(PARKING).name("Parking pass")
                .price(new BigDecimal(parking)).build()));
        return item;
    }

    private static Booking booking(String currency, String rail, String total, BookingItem... items) {
        return Booking.builder().id(UUID.randomUUID()).eventId(EVENT).tenantUserUuid(ORG)
                .status(Booking.BookingStatus.CONFIRMED).confirmationNumber("INN-" + UUID.randomUUID())
                .phoneNumber("+263772000000").currency(currency).paymentRail(rail)
                .totalAmount(new BigDecimal(total)).cashAmount(new BigDecimal(total))
                .createdAt(T).items(List.of(items)).build();
    }

    private static Booking refund(String currency, String total) {
        return Booking.builder().id(UUID.randomUUID()).eventId(EVENT).tenantUserUuid(ORG)
                .status(Booking.BookingStatus.CANCELLED).availabilityReleased(true).currency(currency)
                .confirmationNumber("INN-REV-" + UUID.randomUUID()).totalAmount(new BigDecimal(total))
                .createdAt(T).items(List.of()).build();
    }

    /** A pre-V50 USD booking, a USD one, and two ZWG ones (one refunded later). */
    private void mixed() {
        when(repo.findConfirmedWithItems(eq(ORG), any(), any(), any())).thenReturn(List.of(
                booking(null, "ECOCASH", "100.00", ticket("100.00")),
                booking("USD", "ECOCASH", "50.00", ticket("50.00")),
                booking("ZWG", "ECOCASH", "3040.00", ticket("3040.00")),
                booking("ZWG", "PAYNOW_CARD", "1520.00", ticket("1520.00"))));
        when(repo.findReversed(eq(ORG), any(), any(), any())).thenReturn(List.of(
                refund("USD", "20.00"), refund("ZWG", "608.00")));
    }

    private void usdOnly() {
        when(repo.findConfirmedWithItems(eq(ORG), any(), any(), any())).thenReturn(List.of(
                booking(null, "ECOCASH", "200.00", ticket("100.00"), ticket("100.00")),
                booking("USD", "INNBUCKS_CODE", "100.00", ticket("100.00"))));
        when(repo.findReversed(eq(ORG), any(), any(), any())).thenReturn(List.of(refund(null, "50.00")));
    }

    // ---- revenue summary ---------------------------------------------------------

    @Test
    void summary_usdOnly_readsAsBefore_withOneUsdBlock() {
        usdOnly();

        RevenueSummaryDTO s = service.revenueSummary(ORG, EVENT, DAY, DAY);

        assertThat(s.currency()).isEqualTo("USD");
        assertThat(s.confirmedBookings()).isEqualTo(2);
        assertThat(s.ticketsSold()).isEqualTo(3);
        assertThat(s.netRevenue()).isEqualByComparingTo("300.00");
        assertThat(s.grossRevenue()).isEqualByComparingTo("350.00");
        assertThat(s.refundedAmount()).isEqualByComparingTo("50.00");
        assertThat(s.byPaymentMethod()).extracting("currency").containsOnly("USD");
        assertThat(s.currencies()).singleElement().satisfies(c -> {
            assertThat(c.currency()).isEqualTo("USD");
            assertThat(c.netRevenue()).isEqualByComparingTo(s.netRevenue());
            assertThat(c.confirmedBookings()).isEqualTo(s.confirmedBookings());
        });
    }

    @Test
    void summary_mixed_keepsTheTopLevelUsdOnly_andListsZwgApart() {
        mixed();

        RevenueSummaryDTO s = service.revenueSummary(ORG, EVENT, DAY, DAY);

        // Top level: USD alone (the pre-V50 row counts as USD).
        assertThat(s.currency()).isEqualTo("USD");
        assertThat(s.confirmedBookings()).isEqualTo(2);
        assertThat(s.ticketsSold()).isEqualTo(2);
        assertThat(s.netRevenue()).isEqualByComparingTo("150.00");
        assertThat(s.refundedAmount()).isEqualByComparingTo("20.00");
        assertThat(s.grossRevenue()).isEqualByComparingTo("170.00");
        assertThat(s.averageOrderValue()).isEqualByComparingTo("75.00");
        assertThat(s.byPaymentMethod()).singleElement().satisfies(m -> {
            assertThat(m.amount()).isEqualByComparingTo("150.00");
            assertThat(m.currency()).isEqualTo("USD");
        });

        assertThat(s.currencies()).extracting(CurrencyRevenueDTO::currency).containsExactly("USD", "ZWG");
        CurrencyRevenueDTO zwg = s.currencies().get(1);
        assertThat(zwg.confirmedBookings()).isEqualTo(2);
        assertThat(zwg.netRevenue()).isEqualByComparingTo("4560.00");
        assertThat(zwg.refundedAmount()).isEqualByComparingTo("608.00");
        assertThat(zwg.grossRevenue()).isEqualByComparingTo("5168.00");
        assertThat(zwg.averageOrderValue()).isEqualByComparingTo("2280.00");
        assertThat(zwg.byPaymentMethod()).extracting("currency").containsOnly("ZWG");
        assertThat(zwg.byPaymentMethod()).extracting("amount")
                .usingElementComparator((a, b) -> ((BigDecimal) a).compareTo((BigDecimal) b))
                .containsExactly(new BigDecimal("3040.00"), new BigDecimal("1520.00"));
    }

    @Test
    void summary_withOnlyZwgActivity_hasAZeroUsdTopLevel() {
        when(repo.findConfirmedWithItems(eq(ORG), any(), any(), any())).thenReturn(List.of(
                booking("ZWG", "ECOCASH", "3040.00", ticket("3040.00"))));
        when(repo.findReversed(eq(ORG), any(), any(), any())).thenReturn(List.of());

        RevenueSummaryDTO s = service.revenueSummary(ORG, EVENT, DAY, DAY);

        assertThat(s.netRevenue()).isEqualByComparingTo("0.00");
        assertThat(s.confirmedBookings()).isZero();
        assertThat(s.byPaymentMethod()).isEmpty();
        assertThat(s.currencies()).extracting(CurrencyRevenueDTO::currency).containsExactly("ZWG");
    }

    // ---- per-thing rows ------------------------------------------------------------

    @Test
    void byEvent_oneRowPerCurrency_usdFirst() {
        mixed();

        List<EventRevenueDTO> rows = service.revenueByEvent(ORG, DAY, DAY);

        assertThat(rows).extracting(EventRevenueDTO::currency).containsExactly("USD", "ZWG");
        assertThat(rows.get(0).netRevenue()).isEqualByComparingTo("150.00");
        assertThat(rows.get(0).refundedAmount()).isEqualByComparingTo("20.00");
        assertThat(rows.get(1).netRevenue()).isEqualByComparingTo("4560.00");
        assertThat(rows.get(1).grossRevenue()).isEqualByComparingTo("5168.00");
    }

    @Test
    void byEvent_usdOnly_isOneRow_inUsd() {
        usdOnly();

        assertThat(service.revenueByEvent(ORG, DAY, DAY)).singleElement().satisfies(r -> {
            assertThat(r.currency()).isEqualTo("USD");
            assertThat(r.netRevenue()).isEqualByComparingTo("300.00");
        });
    }

    @Test
    void byCategory_splitsAClassAndItsTiersByCurrency() {
        mixed();

        List<CategoryRevenueDTO> rows = service.revenueByCategory(ORG, EVENT, DAY, DAY);

        assertThat(rows).extracting(CategoryRevenueDTO::currency).containsExactly("USD", "ZWG");
        assertThat(rows.get(0).revenue()).isEqualByComparingTo("150.00");
        assertThat(rows.get(0).ticketsSold()).isEqualTo(2);
        assertThat(rows.get(0).priceTiers()).extracting("currency").containsOnly("USD");
        assertThat(rows.get(1).revenue()).isEqualByComparingTo("4560.00");
        assertThat(rows.get(1).priceTiers()).singleElement().satisfies(t -> {
            assertThat(t.currency()).isEqualTo("ZWG");
            assertThat(t.revenue()).isEqualByComparingTo("4560.00");
        });
    }

    @Test
    void timeSeries_aDayThatSoldInBoth_isTwoBuckets_usdFirst() {
        mixed();

        List<SalesBucketDTO> buckets = service.salesTimeSeries(ORG, EVENT, DAY, DAY, BucketSize.DAY);

        assertThat(buckets).extracting(SalesBucketDTO::bucketStart).containsOnly(DAY);
        assertThat(buckets).extracting(SalesBucketDTO::currency).containsExactly("USD", "ZWG");
        assertThat(buckets.get(0).revenue()).isEqualByComparingTo("150.00");
        assertThat(buckets.get(1).revenue()).isEqualByComparingTo("4560.00");
    }

    @Test
    void addOns_oneRowPerCurrency() {
        when(repo.findConfirmedWithItems(eq(ORG), any(), any(), any())).thenReturn(List.of(
                booking("USD", "ECOCASH", "105.00", ticketWithParking("100.00", "5.00")),
                booking("ZWG", "ECOCASH", "3192.00", ticketWithParking("3040.00", "152.00"))));

        List<AddOnSalesDTO> rows = service.addOnSales(ORG, EVENT, DAY, DAY);

        assertThat(rows).extracting(AddOnSalesDTO::currency).containsExactly("USD", "ZWG");
        assertThat(rows.get(0).revenue()).isEqualByComparingTo("5.00");
        assertThat(rows.get(1).revenue()).isEqualByComparingTo("152.00");
    }

    @Test
    void csv_endsWithEachRowsCurrency() {
        mixed();

        String[] lines = service.confirmedBookingsCsv(ORG, EVENT, DAY, DAY).strip().split("\n");

        assertThat(lines[0]).endsWith(",fares,currency");
        assertThat(lines[1]).endsWith(",USD"); // the pre-V50 row
        assertThat(lines[2]).endsWith(",USD");
        assertThat(lines[3]).contains(",3040.00,").endsWith(",ZWG");
        assertThat(lines[4]).endsWith(",ZWG");
    }

    // ---- cash-up -------------------------------------------------------------------

    @Test
    void cashUp_aSellerWhoTookBothCurrencies_hasATillPerCurrency_andTotalsAreUsdOnly() {
        Booking usd = booking("USD", "CASH", "300.00", ticket("150.00"), ticket("150.00"));
        usd.setSoldByName("alice@example.com");
        Booking zwg = booking("ZWG", "CASH", "4560.00", ticket("4560.00"));
        zwg.setSoldByName("alice@example.com");
        Booking zwgVoided = booking("ZWG", "CASH", "1520.00", ticket("1520.00"));
        zwgVoided.setSoldByName("alice@example.com");
        zwgVoided.setStatus(Booking.BookingStatus.CANCELLED);
        zwgVoided.setCancelReason(Booking.CancelReason.CASH_VOIDED);
        zwgVoided.setVoidedByName("alice@example.com");
        zwgVoided.setVoidedAt(T.plusHours(1));
        when(repo.findCashSalesWithItems(eq(ORG), eq(EVENT), any(), any())).thenReturn(List.of(usd, zwg, zwgVoided));

        CashUpReportDTO report = service.cashUp(ORG, EVENT, DAY, DAY);

        assertThat(report.sellers()).extracting(CashUpReportDTO.Seller::currency).containsExactly("USD", "ZWG");
        assertThat(report.sellers().get(0).net()).isEqualByComparingTo("300.00");
        assertThat(report.sellers().get(1).taken()).isEqualByComparingTo("6080.00");
        assertThat(report.sellers().get(1).returned()).isEqualByComparingTo("1520.00");
        assertThat(report.sellers().get(1).net()).isEqualByComparingTo("4560.00");
        // The top-level totals are USD alone.
        assertThat(report.totals().currency()).isEqualTo("USD");
        assertThat(report.totals().taken()).isEqualByComparingTo("300.00");
        assertThat(report.totals().net()).isEqualByComparingTo("300.00");
        assertThat(report.currencies()).extracting(CashUpReportDTO.Totals::currency).containsExactly("USD", "ZWG");
        assertThat(report.currencies().get(1).net()).isEqualByComparingTo("4560.00");
        assertThat(report.entries()).extracting(CashUpReportDTO.Entry::currency)
                .containsExactly("USD", "ZWG", "ZWG", "ZWG");
    }

    @Test
    void cashUp_usdOnly_hasUsdTotalsAndOneCurrency() {
        Booking usd = booking(null, "CASH", "300.00", ticket("150.00"), ticket("150.00"));
        usd.setSoldByName("alice@example.com");
        when(repo.findCashSalesWithItems(eq(ORG), eq(EVENT), any(), any())).thenReturn(List.of(usd));

        CashUpReportDTO report = service.cashUp(ORG, EVENT, DAY, DAY);

        assertThat(report.sellers()).singleElement().satisfies(s -> assertThat(s.currency()).isEqualTo("USD"));
        assertThat(report.totals().taken()).isEqualByComparingTo("300.00");
        assertThat(report.currencies()).singleElement()
                .satisfies(t -> assertThat(t.taken()).isEqualByComparingTo("300.00"));
    }

    @Test
    void cashUp_nothingSold_hasZeroUsdTotals_andNoCurrencies() {
        when(repo.findCashSalesWithItems(eq(ORG), eq(EVENT), any(), any())).thenReturn(List.of());

        CashUpReportDTO report = service.cashUp(ORG, EVENT, DAY, DAY);

        assertThat(report.totals().currency()).isEqualTo("USD");
        assertThat(report.totals().net()).isEqualByComparingTo("0.00");
        assertThat(report.currencies()).isEmpty();
    }
}
