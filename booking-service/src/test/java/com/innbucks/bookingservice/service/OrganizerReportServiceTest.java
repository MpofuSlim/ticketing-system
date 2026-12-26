package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.dto.report.BucketSize;
import com.innbucks.bookingservice.dto.report.CategoryRevenueDTO;
import com.innbucks.bookingservice.dto.report.PriceTierRevenueDTO;
import com.innbucks.bookingservice.dto.report.EventRevenueDTO;
import com.innbucks.bookingservice.dto.report.RevenueSummaryDTO;
import com.innbucks.bookingservice.dto.report.SalesBucketDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.BadRequestException;
import com.innbucks.bookingservice.repository.ReportScope;
import com.innbucks.bookingservice.testsupport.ReportRowsInMemory;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link OrganizerReportService} over bookings held in memory
 * ({@link ReportRowsInMemory}): the financial maths (gross/refund/net, tickets,
 * cash/points, grouping, time-bucketing, CSV) and the date-window handling.
 * That Postgres adds the same bookings up to the same figures is
 * {@code OrganizerReportRowsPostgresIT}'s.
 */
class OrganizerReportServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID EVENT_A = UUID.randomUUID();
    private static final UUID EVENT_B = UUID.randomUUID();
    private static final UUID CAT_VIP = UUID.randomUUID();
    private static final UUID CAT_GA = UUID.randomUUID();

    /** A window every booking of these tests is in, for those whose window is not the point. */
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 31);

    private static OrganizerReportService service(Booking... bookings) {
        return new OrganizerReportService(new ReportRowsInMemory(bookings), "USD");
    }

    /** The bookings CSV of EVENT_A, by line. */
    private static String[] csv(OrganizerReportService service) {
        return csv(service, ReportEvents.event(EVENT_A)).strip().split("\n");
    }

    private static String csv(OrganizerReportService service, ReportEvents events) {
        StringBuilder out = new StringBuilder();
        try {
            service.writeBookingsCsv(ORG, events, FROM, TO, out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toString();
    }

    private BookingItem item(UUID categoryId, String name, String price) {
        return BookingItem.builder()
                .id(UUID.randomUUID())
                .categoryId(categoryId).categoryName(name)
                .priceAtBooking(new BigDecimal(price))
                .build();
    }

    private Booking confirmed(UUID eventId, String total, String cash, String points,
                              LocalDateTime createdAt, BookingItem... items) {
        return Booking.builder()
                .id(UUID.randomUUID())
                .eventId(eventId)
                .tenantUserUuid(ORG)
                .status(Booking.BookingStatus.CONFIRMED)
                .confirmationNumber("INN-TEST-" + UUID.randomUUID())
                .phoneNumber("+263772000000")
                .totalAmount(new BigDecimal(total))
                .cashAmount(cash == null ? null : new BigDecimal(cash))
                .pointsUsed(points == null ? null : new BigDecimal(points))
                .createdAt(createdAt)
                .items(List.of(items))
                .build();
    }

    private Booking reversed(UUID eventId, String total, LocalDateTime createdAt) {
        return Booking.builder()
                .id(UUID.randomUUID())
                .eventId(eventId)
                .tenantUserUuid(ORG)
                .status(Booking.BookingStatus.CANCELLED)
                .availabilityReleased(true)
                .confirmationNumber("INN-REV-" + UUID.randomUUID())
                .totalAmount(new BigDecimal(total))
                .createdAt(createdAt)
                .items(List.of())
                .build();
    }

    @Test
    void revenueSummary_computesGrossRefundNetTicketsAndSplit() {
        LocalDateTime t = LocalDate.of(2026, 5, 10).atTime(12, 0);
        // 2 confirmed: one pure-cash 2 tickets ($200), one cash+points 1 ticket ($100 = 80 cash + 20 pts)
        OrganizerReportService service = service(
                confirmed(EVENT_A, "200.00", "200.00", null, t,
                        item(CAT_VIP, "VIP", "100.00"), item(CAT_VIP, "VIP", "100.00")),
                confirmed(EVENT_A, "100.00", "80.00", "20.00", t,
                        item(CAT_GA, "General", "100.00")),
                // 1 reversed: $50 refund
                reversed(EVENT_A, "50.00", t));

        RevenueSummaryDTO s = service.revenueSummary(ORG, EVENT_A,
                LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31));

        assertThat(s.confirmedBookings()).isEqualTo(2);
        assertThat(s.ticketsSold()).isEqualTo(3);
        assertThat(s.netRevenue()).isEqualByComparingTo("300.00");    // confirmed total
        assertThat(s.refundedAmount()).isEqualByComparingTo("50.00");
        assertThat(s.refundedBookings()).isEqualTo(1);
        assertThat(s.grossRevenue()).isEqualByComparingTo("350.00");  // confirmed + reversed
        assertThat(s.cashCollected()).isEqualByComparingTo("280.00");
        assertThat(s.pointsRedeemed()).isEqualByComparingTo("20.00");
        assertThat(s.averageOrderValue()).isEqualByComparingTo("150.00"); // 300 / 2
        assertThat(s.currency()).isEqualTo("USD");
        assertThat(s.eventId()).isEqualTo(EVENT_A);
    }

    @Test
    void aSeriesReport_readsTheSeriesDatesOnly() {
        LocalDateTime t = LocalDate.of(2026, 12, 5).atTime(12, 0);
        UUID otherEvent = UUID.randomUUID();
        OrganizerReportService service = service(
                confirmed(EVENT_A, "100.00", "100.00", null, t, item(CAT_VIP, "VIP", "100.00")),
                confirmed(EVENT_B, "50.00", "50.00", null, t, item(CAT_GA, "General", "50.00")),
                confirmed(otherEvent, "900.00", "900.00", null, t, item(CAT_GA, "General", "900.00")),
                reversed(EVENT_B, "20.00", t), reversed(otherEvent, "300.00", t));
        UUID seriesId = UUID.randomUUID();
        ReportEvents series = ReportEvents.series(seriesId, java.util.Set.of(EVENT_A, EVENT_B));

        RevenueSummaryDTO s = service.revenueSummary(ORG, series,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        assertThat(s.confirmedBookings()).isEqualTo(2);
        assertThat(s.netRevenue()).isEqualByComparingTo("150.00");
        assertThat(s.refundedAmount()).isEqualByComparingTo("20.00");
        assertThat(s.eventId()).isNull();

        assertThat(service.revenueByEvent(ORG, series, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)))
                .extracting(EventRevenueDTO::eventId).containsExactlyInAnyOrder(EVENT_A, EVENT_B);
        assertThat(csv(service, series)).contains(EVENT_A.toString(), EVENT_B.toString())
                .doesNotContain(otherEvent.toString());
        assertThat(service.resolvedMeta(ORG, series, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31))
                .seriesId()).isEqualTo(seriesId);
    }

    @Test
    void aSeriesByCategory_addsUpEachTicketTypeByName_acrossDatesWithTheirOwnIds() {
        LocalDateTime t = LocalDate.of(2026, 12, 5).atTime(12, 0);
        // Each date copied the template's types by name, so each has its own VIP and tier ids.
        BookingItem vipA = item(UUID.randomUUID(), "VIP", "80.00");
        vipA.setPriceTierId(UUID.randomUUID());
        vipA.setPriceTierName("Early bird");
        BookingItem vipB = item(UUID.randomUUID(), "VIP", "80.00");
        vipB.setPriceTierId(UUID.randomUUID());
        vipB.setPriceTierName("Early bird");
        BookingItem vipFull = item(UUID.randomUUID(), "VIP", "120.00");
        OrganizerReportService service = service(
                confirmed(EVENT_A, "80.00", "80.00", null, t, vipA),
                confirmed(EVENT_B, "200.00", "200.00", null, t, vipB, vipFull));

        List<CategoryRevenueDTO> rows = service.revenueByCategory(ORG,
                ReportEvents.series(UUID.randomUUID(), java.util.Set.of(EVENT_A, EVENT_B)),
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        assertThat(rows).hasSize(1);
        CategoryRevenueDTO vip = rows.get(0);
        assertThat(vip.categoryId()).isNull();
        assertThat(vip.categoryName()).isEqualTo("VIP");
        assertThat(vip.ticketsSold()).isEqualTo(3);
        assertThat(vip.revenue()).isEqualByComparingTo("280.00");
        assertThat(vip.priceTiers()).extracting(tier -> tier.priceTierId() + "|" + tier.name() + "|"
                        + tier.ticketsSold() + "|" + tier.revenue().toPlainString())
                .containsExactly("null|Early bird|2|160.00", "null|Full price|1|120.00");
    }

    private Booking paidBy(String rail, String total, LocalDateTime createdAt, BookingItem... items) {
        Booking b = confirmed(EVENT_A, total, total, null, createdAt, items);
        b.setPaymentRail(rail);
        return b;
    }

    @Test
    void revenueSummary_splitsNetByPaymentMethod_andTheRowsAddUpToTheTotals() {
        LocalDateTime t = LocalDate.of(2026, 10, 20).atTime(12, 0);
        OrganizerReportService service = service(
                paidBy("INNBUCKS_CODE", "200.00", t, item(CAT_GA, "GA", "100.00"), item(CAT_GA, "GA", "100.00")),
                paidBy("INNBUCKS_CODE", "100.00", t, item(CAT_GA, "GA", "100.00")),
                paidBy("ECOCASH", "300.00", t,
                        item(CAT_GA, "GA", "100.00"), item(CAT_GA, "GA", "100.00"), item(CAT_GA, "GA", "100.00")),
                paidBy("ZIMSWITCH_CARD", "100.00", t, item(CAT_GA, "GA", "100.00")),
                paidBy(null, "50.00", t, item(CAT_GA, "GA", "50.00")),
                // A refund is not money kept, so it is in no payment-method row.
                reversed(EVENT_A, "100.00", t));

        RevenueSummaryDTO s = service.revenueSummary(ORG, EVENT_A,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31));

        assertThat(s.byPaymentMethod())
                .extracting(m -> m.method() + "|" + m.label() + "|" + m.bookings() + "|" + m.ticketsSold() + "|"
                        + m.amount().toPlainString())
                .containsExactly(
                        "ECOCASH|EcoCash|1|3|300.00",
                        "INNBUCKS|InnBucks|2|3|300.00",
                        "CARD|Bank card (ZimSwitch)|1|1|100.00",
                        "NOT_RECORDED|Not recorded|1|1|50.00");
        assertThat(s.byPaymentMethod().stream().map(m -> m.amount()).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(s.netRevenue());
        assertThat(s.byPaymentMethod().stream().mapToLong(m -> m.bookings()).sum())
                .isEqualTo(s.confirmedBookings());
        assertThat(s.byPaymentMethod().stream().mapToLong(m -> m.ticketsSold()).sum())
                .isEqualTo(s.ticketsSold());
    }

    @Test
    void revenueSummary_emptyPeriod_isAllZeroNotNullAndNoDivideByZero() {
        RevenueSummaryDTO s = service().revenueSummary(ORG, (UUID) null, null, null);

        assertThat(s.confirmedBookings()).isZero();
        assertThat(s.netRevenue()).isEqualByComparingTo("0.00");
        assertThat(s.averageOrderValue()).isEqualByComparingTo("0.00"); // no ArithmeticException
        assertThat(s.byPaymentMethod()).isEmpty();
    }

    @Test
    void revenueByEvent_groupsPerEventAndSortsByNetDescending() {
        LocalDateTime t = LocalDate.of(2026, 5, 10).atTime(9, 0);
        OrganizerReportService service = service(
                confirmed(EVENT_B, "100.00", "100.00", null, t, item(CAT_GA, "General", "100.00")),
                confirmed(EVENT_A, "300.00", "300.00", null, t,
                        item(CAT_VIP, "VIP", "150.00"), item(CAT_VIP, "VIP", "150.00")),
                reversed(EVENT_A, "20.00", t));

        List<EventRevenueDTO> rows = service.revenueByEvent(ORG, FROM, TO);

        assertThat(rows).hasSize(2);
        // EVENT_A first (net 300 > 100)
        assertThat(rows.get(0).eventId()).isEqualTo(EVENT_A);
        assertThat(rows.get(0).netRevenue()).isEqualByComparingTo("300.00");
        assertThat(rows.get(0).refundedAmount()).isEqualByComparingTo("20.00");
        assertThat(rows.get(0).grossRevenue()).isEqualByComparingTo("320.00");
        assertThat(rows.get(0).ticketsSold()).isEqualTo(2);
        assertThat(rows.get(1).eventId()).isEqualTo(EVENT_B);
        assertThat(rows.get(1).netRevenue()).isEqualByComparingTo("100.00");
    }

    @Test
    void revenueByCategory_sumsItemPricesPerClass() {
        LocalDateTime t = LocalDate.of(2026, 5, 10).atTime(9, 0);
        OrganizerReportService service = service(
                confirmed(EVENT_A, "300.00", "300.00", null, t,
                        item(CAT_VIP, "VIP", "150.00"), item(CAT_VIP, "VIP", "150.00")),
                confirmed(EVENT_A, "100.00", "100.00", null, t,
                        item(CAT_GA, "General", "100.00")));

        List<CategoryRevenueDTO> rows = service.revenueByCategory(ORG, EVENT_A, FROM, TO);

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).categoryName()).isEqualTo("VIP"); // 300 > 100, sorted desc
        assertThat(rows.get(0).ticketsSold()).isEqualTo(2);
        assertThat(rows.get(0).revenue()).isEqualByComparingTo("300.00");
        assertThat(rows.get(1).categoryName()).isEqualTo("General");
        assertThat(rows.get(1).revenue()).isEqualByComparingTo("100.00");
    }

    private BookingItem tiered(UUID categoryId, String price, UUID tierId, String tierName) {
        BookingItem item = item(categoryId, "VIP", price);
        item.setPriceTierId(tierId);
        item.setPriceTierName(tierName);
        return item;
    }

    @Test
    void revenueByCategory_splitsEachClassByPriceTier_inTheOrderTheyFirstSold_fullPriceLast() {
        UUID early = UUID.randomUUID();
        UUID phase = UUID.randomUUID();
        LocalDateTime t = LocalDate.of(2026, 9, 1).atTime(9, 0);
        OrganizerReportService service = service(
                confirmed(EVENT_A, "200.00", "200.00", null, t,
                        tiered(CAT_VIP, "100.00", early, "Early bird"), tiered(CAT_VIP, "100.00", early, "Early bird")),
                confirmed(EVENT_A, "270.00", "270.00", null, t.plusDays(1),
                        tiered(CAT_VIP, "150.00", null, null), tiered(CAT_VIP, "120.00", phase, "Phase 1")));

        CategoryRevenueDTO vip = service.revenueByCategory(ORG, EVENT_A, FROM, TO).get(0);

        assertThat(vip.ticketsSold()).isEqualTo(4);
        assertThat(vip.revenue()).isEqualByComparingTo("470.00");
        assertThat(vip.priceTiers()).extracting(PriceTierRevenueDTO::name)
                .containsExactly("Early bird", "Phase 1", "Full price");
        assertThat(vip.priceTiers().get(0).priceTierId()).isEqualTo(early);
        assertThat(vip.priceTiers().get(0).ticketsSold()).isEqualTo(2);
        assertThat(vip.priceTiers().get(0).revenue()).isEqualByComparingTo("200.00");
        assertThat(vip.priceTiers().get(2).priceTierId()).isNull();
        assertThat(vip.priceTiers().get(2).revenue()).isEqualByComparingTo("150.00");
    }

    @Test
    void revenueByCategory_aClassWithoutTiers_isOneFullPriceRow() {
        LocalDateTime t = LocalDate.of(2026, 5, 10).atTime(9, 0);
        OrganizerReportService service = service(
                confirmed(EVENT_A, "100.00", "100.00", null, t, item(CAT_GA, "General", "100.00")));

        CategoryRevenueDTO general = service.revenueByCategory(ORG, EVENT_A, FROM, TO).get(0);

        assertThat(general.priceTiers()).hasSize(1);
        assertThat(general.priceTiers().get(0).name()).isEqualTo("Full price");
        assertThat(general.priceTiers().get(0).ticketsSold()).isEqualTo(1);
    }

    @Test
    void revenueByCategory_requiresEventId() {
        assertThatThrownBy(() -> service().revenueByCategory(ORG, (UUID) null, null, null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("eventId or seriesId is required");
    }

    @Test
    void salesTimeSeries_bucketsByDay_andOmitsEmptyDays() {
        LocalDateTime d4 = LocalDate.of(2026, 5, 4).atTime(10, 0);
        LocalDateTime d4b = LocalDate.of(2026, 5, 4).atTime(18, 0);
        LocalDateTime d6 = LocalDate.of(2026, 5, 6).atTime(11, 0);
        OrganizerReportService service = service(
                confirmed(EVENT_A, "100.00", "100.00", null, d4, item(CAT_GA, "General", "100.00")),
                confirmed(EVENT_A, "200.00", "200.00", null, d4b,
                        item(CAT_VIP, "VIP", "100.00"), item(CAT_VIP, "VIP", "100.00")),
                confirmed(EVENT_A, "100.00", "100.00", null, d6, item(CAT_GA, "General", "100.00")));

        List<SalesBucketDTO> series = service.salesTimeSeries(ORG, (UUID) null,
                LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31), BucketSize.DAY);

        assertThat(series).hasSize(2); // May 4 and May 6; May 5 omitted (no sales)
        assertThat(series.get(0).bucketStart()).isEqualTo(LocalDate.of(2026, 5, 4));
        assertThat(series.get(0).confirmedBookings()).isEqualTo(2);
        assertThat(series.get(0).ticketsSold()).isEqualTo(3);
        assertThat(series.get(0).revenue()).isEqualByComparingTo("300.00");
        assertThat(series.get(1).bucketStart()).isEqualTo(LocalDate.of(2026, 5, 6));
    }

    @Test
    void salesTimeSeries_weekBucketKeysOnMonday() {
        // 2026-05-06 is a Wednesday; its ISO week starts Monday 2026-05-04.
        LocalDateTime wed = LocalDate.of(2026, 5, 6).atTime(11, 0);
        LocalDateTime fri = LocalDate.of(2026, 5, 8).atTime(11, 0);
        OrganizerReportService service = service(
                confirmed(EVENT_A, "100.00", "100.00", null, wed, item(CAT_GA, "General", "100.00")),
                confirmed(EVENT_A, "100.00", "100.00", null, fri, item(CAT_GA, "General", "100.00")));

        List<SalesBucketDTO> series = service.salesTimeSeries(ORG, (UUID) null,
                LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31), BucketSize.WEEK);

        assertThat(series).hasSize(1);
        assertThat(series.get(0).bucketStart()).isEqualTo(LocalDate.of(2026, 5, 4)); // Monday
        assertThat(series.get(0).confirmedBookings()).isEqualTo(2);
    }

    @Test
    void csv_hasHeaderAndOneRowPerConfirmedBookingWithMaskedPhone() {
        LocalDateTime t = LocalDate.of(2026, 5, 2).atTime(15, 45);
        OrganizerReportService service = service(
                confirmed(EVENT_A, "200.00", "200.00", null, t,
                        item(CAT_VIP, "VIP", "100.00"), item(CAT_VIP, "VIP", "100.00")));

        String[] lines = csv(service);

        assertThat(lines[0]).isEqualTo(
                "confirmationNumber,eventId,createdAt,ticketsSold,totalAmount,cashAmount,pointsUsed,phone,customerName,attendees,promoCode,discountAmount,paymentMethod,assignedNumbers,seats,fares,currency");
        assertThat(lines).hasSize(2);
        assertThat(lines[1]).contains(",2,200.00,200.00,0.00,");
        assertThat(lines[1]).doesNotContain("+263772000000"); // raw phone must be masked
        // Pre-V22 booking: the later columns are simply empty.
        assertThat(lines[1]).endsWith(",,,,,USD");
    }

    @Test
    void csv_carriesThePurchaserName_andTheNamedAttendees_namesOnly() {
        LocalDateTime t = LocalDate.of(2026, 5, 2).atTime(15, 45);
        BookingItem own = item(CAT_VIP, "VIP", "100.00");
        BookingItem guest = item(CAT_VIP, "VIP", "100.00");
        guest.setAttendeeName("Tendai Ncube");
        guest.setAttendeeEmail("tendai@example.com");
        guest.setAttendeePhone("+263772000000");
        BookingItem guest2 = item(CAT_VIP, "VIP", "100.00");
        guest2.setAttendeeName("Rudo, Sibanda"); // comma forces CSV quoting
        Booking b = confirmed(EVENT_A, "300.00", "300.00", null, t, own, guest, guest2);
        b.setCustomerName("Alice Moyo");
        OrganizerReportService service = service(b);

        String[] lines = csv(service);

        assertThat(lines[1]).endsWith(",Alice Moyo,\"Tendai Ncube; Rudo, Sibanda\",,,,,,,USD");
        // The ledger is names-only: attendee contact belongs to /bookings/by-event.
        assertThat(lines[1]).doesNotContain("tendai@example.com").doesNotContain("+263772000000");
    }

    @Test
    void csv_carriesThePromoCode_andItsDiscount_atTheEnd() {
        LocalDateTime t = LocalDate.of(2026, 5, 2).atTime(15, 45);
        Booking b = confirmed(EVENT_A, "180.00", "180.00", null, t,
                item(CAT_VIP, "VIP", "90.00"), item(CAT_VIP, "VIP", "90.00"));
        b.setPromoCode("EARLY10");
        b.setDiscountAmount(new BigDecimal("20.00"));
        OrganizerReportService service = service(b);

        String[] lines = csv(service);

        assertThat(lines[1]).contains(",2,180.00,180.00,0.00,").endsWith(",EARLY10,20.00,,,,,USD");
    }

    @Test
    void csv_carriesThePaymentMethod_inWords_atTheEnd() {
        LocalDateTime t = LocalDate.of(2026, 5, 2).atTime(15, 45);
        Booking ecocash = confirmed(EVENT_A, "100.00", "100.00", null, t, item(CAT_VIP, "VIP", "100.00"));
        ecocash.setPaymentRail("ECOCASH");
        Booking card = confirmed(EVENT_A, "100.00", "100.00", null, t.plusMinutes(1), item(CAT_VIP, "VIP", "100.00"));
        card.setPaymentRail("ZIMSWITCH_CARD");
        Booking code = confirmed(EVENT_A, "100.00", "100.00", null, t.plusMinutes(2), item(CAT_VIP, "VIP", "100.00"));
        code.setPaymentRail("INNBUCKS_CODE");
        OrganizerReportService service = service(ecocash, card, code);

        String[] lines = csv(service);

        assertThat(lines[1]).endsWith(",,,EcoCash,,,,USD");
        assertThat(lines[2]).endsWith(",,,Bank card (ZimSwitch),,,,USD");
        assertThat(lines[3]).endsWith(",,,InnBucks,,,,USD");
    }

    @Test
    void csv_endsWithTheBookingsAssignedNumbers_inTicketOrder() {
        LocalDateTime t = LocalDate.of(2026, 5, 2).atTime(15, 45);
        BookingItem second = item(CAT_VIP, "VIP", "100.00");
        second.setSeatNumber(2);
        second.setAssignedNumber("T015");
        BookingItem first = item(CAT_VIP, "VIP", "100.00");
        first.setSeatNumber(1);
        first.setAssignedNumber("T014");
        OrganizerReportService service = service(
                confirmed(EVENT_A, "200.00", "200.00", null, t, second, first));

        String[] lines = csv(service);

        assertThat(lines[1]).endsWith(",T014; T015,,,USD");
    }

    @Test
    void csv_endsWithTheBookingsSeats_andTheirGates_inTicketOrder() {
        LocalDateTime t = LocalDate.of(2026, 5, 2).atTime(15, 45);
        BookingItem second = item(CAT_VIP, "VIP", "100.00");
        second.setSeatNumber(2);
        second.setSeatingBlockId(UUID.randomUUID());
        second.setSeatingSection("N1");
        second.setSeatKey("N1:A:13");
        BookingItem first = item(CAT_VIP, "VIP", "100.00");
        first.setSeatNumber(1);
        first.setSeatingBlockId(UUID.randomUUID());
        first.setSeatingSection("N1");
        first.setSeatKey("N1:A:12");
        first.setSeatingGates(List.of(new com.innbucks.bookingservice.dto.SeatingGateDTO("G3", "Gate 3")));
        OrganizerReportService service = service(
                confirmed(EVENT_A, "200.00", "200.00", null, t, second, first));

        String[] lines = csv(service);

        // Quoted: the places carry commas.
        assertThat(lines[1]).endsWith(",\"Section N1, Row A, Seat 12 (Gate 3); Section N1, Row A, Seat 13\",,USD");
    }

    @Test
    void csv_endsWithTheBookingsFares_countedByName() {
        LocalDateTime t = LocalDate.of(2026, 5, 2).atTime(15, 45);
        BookingItem adult = item(CAT_VIP, "VIP", "100.00");
        adult.setSeatNumber(1);
        BookingItem child = item(CAT_VIP, "VIP", "50.00");
        child.setSeatNumber(2);
        child.setFareType("CHILD");
        child.setFareName("Child");
        BookingItem child2 = item(CAT_VIP, "VIP", "50.00");
        child2.setSeatNumber(3);
        child2.setFareType("CHILD");
        child2.setFareName("Child");
        BookingItem infant = item(CAT_VIP, "VIP", "0.00");
        infant.setSeatNumber(4);
        infant.setFareType("INFANT");
        infant.setFareName("Infant on a lap");
        infant.setPlaceTaken(false);
        OrganizerReportService service = service(
                confirmed(EVENT_A, "200.00", "200.00", null, t, infant, child, adult, child2));

        String[] lines = csv(service);

        assertThat(lines[1]).endsWith(",2 x Child; 1 x Infant on a lap,USD");
    }

    private static void soldForCash(Booking b, String seller) {
        b.setPaymentRail("CASH");
        b.setSoldByUserUuid(UUID.randomUUID());
        b.setSoldByName(seller);
    }

    @Test
    void cashUp_countsEachSaleOnTheDayItWasMade_andEachVoidOnItsOwnDay_perSeller() {
        LocalDate day = LocalDate.of(2026, 11, 20);
        Booking kept = confirmed(EVENT_A, "300.00", "300.00", null, day.atTime(8, 2),
                item(CAT_VIP, "VIP", "150.00"), item(CAT_VIP, "VIP", "150.00"));
        soldForCash(kept, "alice@example.com");
        Booking voidedSameDay = confirmed(EVENT_A, "150.00", "150.00", null, day.atTime(9, 40),
                item(CAT_VIP, "VIP", "150.00"));
        soldForCash(voidedSameDay, "bob@example.com");
        voidedSameDay.setStatus(Booking.BookingStatus.CANCELLED);
        voidedSameDay.setCancelReason(Booking.CancelReason.CASH_VOIDED);
        voidedSameDay.setVoidedByName("alice@example.com");
        voidedSameDay.setVoidedAt(day.atTime(9, 52));
        voidedSameDay.setVoidReason("Buyer changed their mind");
        Booking voidedToday = confirmed(EVENT_A, "50.00", "50.00", null, day.minusDays(1).atTime(16, 0),
                item(CAT_GA, "GA", "50.00"));
        soldForCash(voidedToday, "bob@example.com");
        voidedToday.setStatus(Booking.BookingStatus.CANCELLED);
        voidedToday.setCancelReason(Booking.CancelReason.CASH_VOIDED);
        voidedToday.setVoidedByName("bob@example.com");
        voidedToday.setVoidedAt(day.atTime(7, 0));

        var report = service(voidedToday, kept, voidedSameDay).cashUp(ORG, EVENT_A, day, day);

        assertThat(report.sellers()).extracting("seller").containsExactly("alice@example.com", "bob@example.com");
        var alice = report.sellers().get(0);
        assertThat(alice.sales()).isEqualTo(1);
        assertThat(alice.taken()).isEqualByComparingTo("300.00");
        assertThat(alice.voids()).isEqualTo(1);
        assertThat(alice.returned()).isEqualByComparingTo("150.00");
        assertThat(alice.net()).isEqualByComparingTo("150.00");
        var bob = report.sellers().get(1);
        assertThat(bob.sales()).isEqualTo(1); // yesterday's sale is not today's cash
        assertThat(bob.taken()).isEqualByComparingTo("150.00");
        assertThat(bob.voids()).isEqualTo(1);
        assertThat(bob.returned()).isEqualByComparingTo("50.00");
        assertThat(report.totals().taken()).isEqualByComparingTo("450.00");
        assertThat(report.totals().returned()).isEqualByComparingTo("200.00");
        assertThat(report.totals().net()).isEqualByComparingTo("250.00");
        assertThat(report.totals().tickets()).isEqualTo(3);
        assertThat(report.entries()).extracting("type").containsExactly("VOID", "SALE", "SALE", "VOID");
        assertThat(report.entries().get(3).reason()).isEqualTo("Buyer changed their mind");
    }

    @Test
    void cashUp_putsAnAgentsSaleAndItsVoid_onTheAgentsOwnTill_evenWhenTwoAgentsShareAName() {
        LocalDate day = LocalDate.of(2026, 11, 20);
        UUID agentOne = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID agentTwo = UUID.fromString("00000000-0000-4000-8000-000000000002");
        Booking organizers = confirmed(EVENT_A, "100.00", "100.00", null, day.atTime(8, 0),
                item(CAT_VIP, "VIP", "100.00"));
        soldForCash(organizers, "organizer@example.com");
        Booking agentSale = confirmed(EVENT_A, "150.00", "150.00", null, day.atTime(9, 0),
                item(CAT_VIP, "VIP", "150.00"));
        soldForCash(agentSale, "Tendai Moyo");
        agentSale.setSoldByAgentId(agentOne);
        agentSale.setStatus(Booking.BookingStatus.CANCELLED);
        agentSale.setCancelReason(Booking.CancelReason.CASH_VOIDED);
        agentSale.setVoidedByName("organizer@example.com");
        agentSale.setVoidedAt(day.atTime(9, 30));
        Booking namesake = confirmed(EVENT_A, "50.00", "50.00", null, day.atTime(10, 0),
                item(CAT_GA, "GA", "50.00"));
        soldForCash(namesake, "Tendai Moyo");
        namesake.setSoldByAgentId(agentTwo);

        var report = service(organizers, agentSale, namesake).cashUp(ORG, EVENT_A, day, day);

        assertThat(report.sellers()).extracting("seller")
                .containsExactly("organizer@example.com", "Tendai Moyo", "Tendai Moyo");
        var organizerTill = report.sellers().get(0);
        assertThat(organizerTill.voids()).as("the organizer pressed void, the agent's cash came back").isZero();
        assertThat(organizerTill.agentId()).isNull();
        var tendai = report.sellers().get(1);
        assertThat(tendai.agentId()).isEqualTo(agentOne);
        assertThat(tendai.taken()).isEqualByComparingTo("150.00");
        assertThat(tendai.returned()).isEqualByComparingTo("150.00");
        assertThat(tendai.net()).isEqualByComparingTo("0.00");
        assertThat(report.sellers().get(2).agentId()).isEqualTo(agentTwo);
        assertThat(report.sellers().get(2).net()).isEqualByComparingTo("50.00");
        assertThat(report.entries()).extracting("by")
                .containsExactly("organizer@example.com", "Tendai Moyo", "Tendai Moyo", "Tendai Moyo");
    }

    @Test
    void resolveRange_rejectsFromAfterTo() {
        assertThatThrownBy(() -> service().revenueSummary(ORG, (UUID) null,
                LocalDate.of(2026, 6, 1), LocalDate.of(2026, 5, 1)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("must not be after");
    }

    @Test
    void resolveRange_defaultsToLast30DaysWhenUnset() {
        // [from 00:00, (to+1) 00:00): 30 calendar days, today and the first one whole.
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate first = today.minusDays(29);
        OrganizerReportService service = service(
                confirmed(EVENT_A, "1.00", null, null, first.atStartOfDay().minusNanos(1000)),
                confirmed(EVENT_A, "10.00", null, null, first.atStartOfDay()),
                confirmed(EVENT_A, "100.00", null, null, today.plusDays(1).atStartOfDay().minusNanos(1000)),
                confirmed(EVENT_A, "1000.00", null, null, today.plusDays(1).atStartOfDay()));

        assertThat(service.revenueSummary(ORG, (UUID) null, null, null).netRevenue())
                .isEqualByComparingTo("110.00");
    }

    // ------------------------------------------------------------------
    // What a report lists is bounded; what it adds up is not.
    // ------------------------------------------------------------------

    @Test
    void cashUp_listsTheNewestSales_andCountsEveryOne() {
        LocalDate day = LocalDate.of(2026, 11, 20);
        Booking[] sales = new Booking[OrganizerReportService.MAX_CASH_UP_ENTRIES + 2];
        for (int i = 0; i < sales.length; i++) {
            sales[i] = confirmed(EVENT_A, "10.00", "10.00", null, day.atTime(8, 0).plusSeconds(i));
            soldForCash(sales[i], "alice@example.com");
        }

        var report = service(sales).cashUp(ORG, EVENT_A, day, day);

        assertThat(report.entriesTruncated()).isTrue();
        assertThat(report.entries()).hasSize(OrganizerReportService.MAX_CASH_UP_ENTRIES);
        assertThat(report.entries().get(0).at()).as("oldest of the newest first").isEqualTo(day.atTime(8, 0, 2));
        assertThat(report.sellers()).singleElement().satisfies(s -> assertThat(s.sales()).isEqualTo(sales.length));
        assertThat(report.totals().taken()).isEqualByComparingTo(new BigDecimal("10.00")
                .multiply(BigDecimal.valueOf(sales.length)));

        Booking[] whole = java.util.Arrays.copyOf(sales, OrganizerReportService.MAX_CASH_UP_ENTRIES);
        assertThat(service(whole).cashUp(ORG, EVENT_A, day, day).entriesTruncated()).isNull();
    }

    @Test
    void csv_isReadAPageAtATime_everyBookingOnce_oldestFirst() {
        Booking[] sold = new Booking[2 * OrganizerReportService.LEDGER_PAGE + 1];
        for (int i = 0; i < sold.length; i++) {
            // In fives of one moment, so a page ends between bookings of the same one.
            sold[i] = confirmed(EVENT_A, "10.00", "10.00", null, FROM.atTime(8, 0).plusSeconds(i / 5));
        }

        String[] lines = csv(service(sold));

        assertThat(lines).hasSize(sold.length + 1);
        assertThat(java.util.Arrays.stream(lines).skip(1).map(l -> l.split(",")[0]).toList())
                .containsExactlyInAnyOrderElementsOf(java.util.Arrays.stream(sold)
                        .map(Booking::getConfirmationNumber).toList());
        assertThat(java.util.Arrays.stream(lines).skip(1).map(l -> l.split(",")[2]).toList()).isSorted();
    }

    @Test
    void csv_ofMoreBookingsThanOneFileHolds_isRefused_andNothingIsWritten() {
        OrganizerReportService service = new OrganizerReportService(new ReportRowsInMemory() {
            @Override
            public long countConfirmed(ReportScope scope) {
                return OrganizerReportService.MAX_EXPORT_BOOKINGS + 1L;
            }
        }, "USD");
        StringBuilder out = new StringBuilder();

        assertThatThrownBy(() -> service.writeBookingsCsv(ORG, ReportEvents.all(), FROM, TO, out))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.data()).containsEntry("errorCode", "EXPORT_TOO_LARGE")
                            .containsEntry("bookings", 100_001L).containsEntry("maxBookings", 100_000);
                })
                .hasMessage("This export has 100,001 bookings and one file holds at most 100,000. "
                        + "Choose a shorter period or one event.");
        assertThat(out).isEmpty();
    }

    // ------------------------------------------------------------------
    // Report provenance (§5.5): the resolved window + scope stamped on the
    // response, so an exported spreadsheet keeps the context its numbers mean
    // nothing without.
    // ------------------------------------------------------------------

    @Test
    void resolvedMeta_reportsTheDefaultedWindow_notTheRequestedNulls() {
        // The whole point: a caller who names no window gets a report over the
        // last 30 days, and the meta has to say so. Echoing the request back
        // would print "null to null" on a report that plainly covers a period.
        var meta = service().resolvedMeta(ORG, (UUID) null, null, null);

        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        assertThat(meta.to()).isEqualTo(today);
        assertThat(meta.from()).isEqualTo(today.minusDays(29));
        // 30 days inclusive — the same span the queries run over.
        assertThat(ChronoUnit.DAYS.between(meta.from(), meta.to())).isEqualTo(29);
    }

    @Test
    void resolvedMeta_passesAnExplicitWindowThrough() {
        var meta = service().resolvedMeta(ORG, EVENT_A, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31));

        assertThat(meta.from()).isEqualTo(LocalDate.of(2026, 5, 1));
        assertThat(meta.to()).isEqualTo(LocalDate.of(2026, 5, 31));
        assertThat(meta.eventId()).isEqualTo(EVENT_A);
    }

    @Test
    void resolvedMeta_marksPlatformWideWhenThereIsNoOrganizerScope() {
        // A null organizerUuid means platform staff reading across every
        // organizer. platformWide states that explicitly rather than leaving a
        // client to infer it from the null, which reads equally like "unknown".
        var meta = service().resolvedMeta(null, (UUID) null, null, null);

        assertThat(meta.organizerUuid()).isNull();
        assertThat(meta.platformWide()).isTrue();
    }

    @Test
    void resolvedMeta_isNotPlatformWideForAnOrganizer() {
        var meta = service().resolvedMeta(ORG, (UUID) null, null, null);

        assertThat(meta.organizerUuid()).isEqualTo(ORG);
        assertThat(meta.platformWide()).isFalse();
    }

    @Test
    void resolvedMeta_rejectsAnInvertedWindow_likeTheQueriesDo() {
        // Shares resolveRange with the queries, so a bad range fails the same
        // way whether or not the caller reads the meta.
        assertThatThrownBy(() -> service().resolvedMeta(ORG, (UUID) null, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 5, 31)))
                .isInstanceOf(BadRequestException.class);
    }
}
