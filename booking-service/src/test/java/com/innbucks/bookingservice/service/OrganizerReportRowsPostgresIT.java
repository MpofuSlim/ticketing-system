package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.answers.BookingAnswersCipher;
import com.innbucks.bookingservice.config.MarketTimeZone;
import com.innbucks.bookingservice.dto.BookingAddOnDTO;
import com.innbucks.bookingservice.dto.SeatingGateDTO;
import com.innbucks.bookingservice.dto.report.BucketSize;
import com.innbucks.bookingservice.dto.report.CashUpReportDTO;
import com.innbucks.bookingservice.entity.AgentCashHandover;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.Booking.BookingStatus;
import com.innbucks.bookingservice.entity.Booking.CancelReason;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.export.CsvExports;
import com.innbucks.bookingservice.repository.AgentCashHandoverRepository;
import com.innbucks.bookingservice.repository.OrganizerReportRepository;
import com.innbucks.bookingservice.repository.OrganizerReportRows;
import com.innbucks.bookingservice.repository.OrganizerReportRows.LedgerPage;
import com.innbucks.bookingservice.repository.OrganizerReportRows.LedgerPlace;
import com.innbucks.bookingservice.repository.ReportScope;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import com.innbucks.bookingservice.testsupport.ReportRowsInMemory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Every report reads the same whether Postgres adds the bookings up
 * ({@link OrganizerReportRows}) or Java does ({@link ReportRowsInMemory}: what
 * those queries mean, and what the report tests' figures are worked out with).
 * Several hundred bookings of every kind, for each mix of organizer, events
 * and window. They are random with a fixed seed, so a difference comes back.
 */
class OrganizerReportRowsPostgresIT extends BookingStockPostgresTestBase {

    private static final int BOOKINGS = 450;
    private static final LocalDate FIRST = LocalDate.of(2026, 10, 1);
    private static final int DAYS = 40;
    private static final LocalDate LAST = FIRST.plusDays(DAYS - 1L);
    /** From this day a ticket type, a price tier, an add-on and an agent go by a new name. */
    private static final LocalDate RENAMED = FIRST.plusDays(20);
    /** A day with sales on its first and last moment, and on the first one after it. */
    private static final LocalDate EDGE = FIRST.plusDays(9);

    @Autowired private OrganizerReportRows rows;
    @Autowired private OrganizerReportRepository reportRepository;
    @Autowired private AgentCashHandoverRepository handovers;
    @Autowired private MarketTimeZone marketTimeZone;
    @Autowired private BookingAnswersCipher answersCipher;
    @Autowired private BookingService bookingService;
    @Autowired private OrganizerReportService reports;
    @Autowired private SalesAgentReportService agentReports;
    @Autowired private BookingQuestionReportService questionReports;
    @Autowired private CsvExports csvExports;

    private record Tier(UUID id, String name) {
    }

    private record TicketType(UUID id, String name, List<Tier> tiers) {
        static TicketType named(String name) {
            return new TicketType(UUID.randomUUID(), name,
                    List.of(new Tier(UUID.randomUUID(), "Early bird"), new Tier(UUID.randomUUID(), "Phase 1")));
        }
    }

    private record Event(UUID id, UUID organizer, List<TicketType> types, UUID parking, UUID lunch) {
        static Event of(UUID organizer) {
            return new Event(UUID.randomUUID(), organizer, List.of(TicketType.named("VIP"),
                    TicketType.named("General")), UUID.randomUUID(), UUID.randomUUID());
        }
    }

    private final Random random = new Random(20261226);
    private final UUID organizer = UUID.randomUUID();
    private final UUID otherOrganizer = UUID.randomUUID();
    /** One account sells for both organizers, another for the first alone and under the same name. */
    private final UUID sellerForBoth = UUID.randomUUID();
    private final UUID namesake = UUID.randomUUID();
    private final Map<UUID, UUID> sellerForBothRows =
            Map.of(organizer, UUID.randomUUID(), otherOrganizer, UUID.randomUUID());
    private final UUID namesakeRow = UUID.randomUUID();
    /** An agent with a handover on record and no sale. */
    private final UUID quietAgentRow = UUID.randomUUID();
    private final UUID size = UUID.randomUUID();
    private final UUID waiver = UUID.randomUUID();

    private final List<Event> events = List.of(Event.of(organizer), Event.of(organizer), Event.of(organizer),
            Event.of(organizer), Event.of(otherOrganizer), Event.of(otherOrganizer));
    /** Three dates of one series: the same ticket types by name, each date's under its own ids. */
    private final ReportEvents series = ReportEvents.series(UUID.randomUUID(),
            Set.of(events.get(0).id(), events.get(1).id(), events.get(2).id()));

    private OrganizerReportRows inMemory;
    private OrganizerReportService expected;
    private SalesAgentReportService expectedForAgents;
    private BookingQuestionReportService expectedForQuestions;

    @BeforeEach
    void setUp() {
        Map<Booking, LocalDateTime> made = new LinkedHashMap<>();
        moments().forEach(at -> made.put(booking(at), at));
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.executeWithoutResult(s -> {
            bookingRepository.saveAll(made.keySet());
            handovers.saveAll(List.of(handover(sellerForBothRows.get(organizer), events.get(0).id(), "USD", 12),
                    handover(sellerForBothRows.get(organizer), null, "ZWG", 15),
                    handover(namesakeRow, null, "USD", 25), handover(quietAgentRow, null, "USD", 5)));
        });
        // The entity stamps its own created_at, and never writes a number.
        jdbc.batchUpdate("UPDATE bookings SET created_at = ? WHERE id = ?", made.entrySet().stream()
                .map(e -> new Object[] {e.getValue(), e.getKey().getId()}).toList());
        jdbc.update("""
                UPDATE booking_items i SET assigned_number = 'T' || i.seat_number || '-' || left(i.id::text, 8),
                       number_label = 'Bib'
                  FROM bookings b
                 WHERE b.id = i.booking_id AND b.event_id = ? AND b.status = 'CONFIRMED'
                """, events.get(1).id());
        readBackIntoMemory();
    }

    private void readBackIntoMemory() {
        List<UUID> ids = jdbc.queryForList("SELECT id FROM bookings WHERE tenant_user_uuid IN (?, ?)", UUID.class,
                organizer, otherOrganizer);
        List<Booking> stored = new TransactionTemplate(txManager)
                .execute(s -> reportRepository.findWithItemsByIdIn(ids));
        inMemory = new ReportRowsInMemory(stored);
        expected = new OrganizerReportService(inMemory, "USD");
        expectedForAgents = new SalesAgentReportService(inMemory, reportRepository, handovers, marketTimeZone, "USD");
        expectedForQuestions = new BookingQuestionReportService(inMemory, bookingRepository, bookingService);
    }

    /** The database is shared by every IT. */
    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM agent_cash_handovers WHERE organizer_uuid = ?", organizer);
        jdbc.update("DELETE FROM booking_items WHERE booking_id IN "
                + "(SELECT id FROM bookings WHERE tenant_user_uuid IN (?, ?))", organizer, otherOrganizer);
        jdbc.update("DELETE FROM bookings WHERE tenant_user_uuid IN (?, ?)", organizer, otherOrganizer);
    }

    // ---- the tests --------------------------------------------------------------------

    @Test
    void everyReport_readsTheSame_forEveryScopeAndWindow() {
        // The comparison is about something: both currencies, every kind of row.
        assertThat(expected.revenueSummary(organizer, ReportEvents.all(), FIRST, LAST).currencies()).hasSize(2)
                .allSatisfy(c -> assertThat(c.refundedBookings()).isPositive())
                .allSatisfy(c -> assertThat(c.byPaymentMethod()).hasSizeGreaterThan(3));
        CashUpReportDTO cashUp = expected.cashUp(organizer, ReportEvents.all(), FIRST, LAST);
        assertThat(cashUp.sellers()).hasSizeGreaterThan(4).anySatisfy(s -> assertThat(s.voids()).isPositive());
        assertThat(expected.addOnSales(organizer, series, FIRST, LAST)).hasSizeGreaterThan(6);
        assertThat(expected.revenueByCategory(organizer, series, FIRST, LAST))
                .anySatisfy(c -> assertThat(c.priceTiers()).hasSizeGreaterThan(3));
        assertThat(expectedForAgents.salesAgents(organizer, null, null, null).agents()).hasSize(3);

        Map<String, Whose> scopes = new LinkedHashMap<>();
        scopes.put("the organizer's events", new Whose(organizer, ReportEvents.all()));
        scopes.put("the organizer's series", new Whose(organizer, series));
        scopes.put("a series with no dates",
                new Whose(organizer, ReportEvents.series(UUID.randomUUID(), Set.of())));
        scopes.put("somebody else's event", new Whose(organizer, ReportEvents.event(events.get(4).id())));
        scopes.put("the other organizer's events", new Whose(otherOrganizer, ReportEvents.all()));
        // Staff read any organizer's. Never every event here: other ITs' bookings are in the database too.
        scopes.put("staff, the series", new Whose(null, series));
        for (int i = 0; i < events.size(); i++) {
            scopes.put("event " + i, new Whose(events.get(i).organizer(),
                    ReportEvents.event(events.get(i).id())));
            scopes.put("staff, event " + i, new Whose(null, ReportEvents.event(events.get(i).id())));
        }
        List<LocalDate[]> windows = List.of(window(FIRST, LAST), window(FIRST, RENAMED.minusDays(1)),
                window(RENAMED.minusDays(3), RENAMED.plusDays(3)), window(EDGE, EDGE), window(EDGE.plusDays(1), LAST),
                window(FIRST.minusDays(9), FIRST.minusDays(2)));

        scopes.forEach((name, scope) -> windows.forEach(w -> assertSame(name + " " + w[0] + " to " + w[1],
                scope.organizer(), scope.events(), w[0], w[1])));
    }

    private record Whose(UUID organizer, ReportEvents events) {
    }

    private void assertSame(String what, UUID owner, ReportEvents of, LocalDate from, LocalDate to) {
        assertThat(reports.revenueSummary(owner, of, from, to)).as("%s: summary", what)
                .isEqualTo(expected.revenueSummary(owner, of, from, to));
        assertThat(reports.revenueByEvent(owner, of, from, to)).as("%s: by event", what)
                .isEqualTo(expected.revenueByEvent(owner, of, from, to));
        for (BucketSize bucket : BucketSize.values()) {
            assertThat(reports.salesTimeSeries(owner, of, from, to, bucket)).as("%s: by %s", what, bucket)
                    .isEqualTo(expected.salesTimeSeries(owner, of, from, to, bucket));
        }
        assertThat(reports.cashUp(owner, of, from, to)).as("%s: cash-up", what)
                .isEqualTo(expected.cashUp(owner, of, from, to));
        assertThat(reports.addOnSales(owner, of, from, to)).as("%s: add-ons", what)
                .isEqualTo(expected.addOnSales(owner, of, from, to));
        if (of.isSeries() || of.eventId() != null) {
            assertThat(reports.revenueByCategory(owner, of, from, to)).as("%s: by ticket type", what)
                    .isEqualTo(expected.revenueByCategory(owner, of, from, to));
        }
        assertThat(ledger(reports, owner, of, from, to)).as("%s: ledger", what)
                .isEqualTo(ledger(expected, owner, of, from, to));
        if (!of.isSeries()) {
            assertThat(agentReports.salesAgents(owner, of.eventId(), from, to)).as("%s: sales agents", what)
                    .isEqualTo(expectedForAgents.salesAgents(owner, of.eventId(), from, to));
        }
    }

    @Test
    void anAgentsOwnSales_andTheOrganizersReportOfThem_readTheSame_openWindowsIncluded() {
        List<LocalDate[]> windows = List.of(window(null, null), window(null, RENAMED), window(RENAMED, null),
                window(FIRST, LAST), window(EDGE, EDGE));
        List<UUID> eventIds = new ArrayList<>(events.stream().map(Event::id).toList());
        eventIds.add(null);
        for (LocalDate[] w : windows) {
            String when = w[0] + " to " + w[1];
            for (UUID eventId : eventIds) {
                for (UUID seller : List.of(sellerForBoth, namesake, UUID.randomUUID())) {
                    assertThat(agentReports.mySales(seller, eventId, w[0], w[1])).as("my sales, %s", when)
                            .isEqualTo(expectedForAgents.mySales(seller, eventId, w[0], w[1]));
                }
                for (UUID owner : List.of(organizer, otherOrganizer)) {
                    assertThat(agentReports.salesAgents(owner, eventId, w[0], w[1])).as("sales agents, %s", when)
                            .isEqualTo(expectedForAgents.salesAgents(owner, eventId, w[0], w[1]));
                }
            }
        }
        assertThat(agentReports.mySales(sellerForBoth, null, null, null).entries()).hasSizeGreaterThan(20);
    }

    @Test
    void anEventsAnswers_areCountedTheSame_andOnlyForItsOrganizer() {
        for (Event event : events) {
            assertThat(questionReports.report(event.organizer(), event.id()))
                    .isEqualTo(expectedForQuestions.report(event.organizer(), event.id()));
            assertThat(questionReports.report(null, event.id()))
                    .isEqualTo(expectedForQuestions.report(null, event.id()));
        }
        assertThat(questionReports.report(organizer, events.get(0).id()).getQuestions()).hasSize(2);
        assertThat(questionReports.report(organizer, events.get(0).id()).getTermsAccepted()).hasSize(3);
        assertThat(questionReports.report(organizer, events.get(4).id()).getConfirmedTickets()).isZero();
        assertThat(questionReports.report(organizer, events.get(4).id()).getQuestions()).isEmpty();
    }

    @Test
    void theLedger_isReadAPageAtATime_noBookingTwiceOrMissing_evenWhenManyShareOneMoment() {
        // Two moments for all of them: a page ends in the middle of one.
        jdbc.update("UPDATE bookings SET created_at = date_trunc('month', created_at) WHERE tenant_user_uuid = ?",
                organizer);
        readBackIntoMemory();
        ReportScope scope = new ReportScope(organizer, null, null, null);
        List<UUID> whole = inMemory.confirmedPage(scope, null, BOOKINGS).bookings().stream().map(Booking::getId)
                .toList();
        assertThat(whole).hasSizeGreaterThan(100).hasSize((int) rows.countConfirmed(scope));

        List<UUID> read = new ArrayList<>();
        LedgerPlace place = null;
        do {
            LedgerPage page = rows.confirmedPage(scope, place, 7);
            assertThat(page.bookings()).hasSizeLessThanOrEqualTo(7)
                    .allSatisfy(b -> assertThat(b.getItems()).isNotNull());
            page.bookings().forEach(b -> read.add(b.getId()));
            place = page.next();
        } while (place != null);

        assertThat(read).isEqualTo(whole);
    }

    @Test
    void theExport_overHttp_isTheWholeLedger_withItsPeriodInTheName() throws Exception {
        MockHttpServletResponse response = mvc.perform(get("/event-organizer/reports/bookings/export")
                .param("from", FIRST.toString()).param("to", LAST.toString())
                .header(HttpHeaders.AUTHORIZATION, organizerSession())).andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("text/csv");
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"organizer-bookings_2026-10-01_to_2026-11-09.csv\"");
        assertThat(response.getContentLengthLong()).isEqualTo(response.getContentAsByteArray().length);
        String csv = response.getContentAsString();
        assertThat(csv).isEqualTo(ledger(expected, organizer, ReportEvents.all(), FIRST, LAST));
        assertThat(csv.lines().count())
                .isEqualTo(1 + rows.countConfirmed(new ReportScope(organizer, null, FIRST.atStartOfDay(),
                        LAST.plusDays(1).atStartOfDay())));
    }

    @Test
    void aRefusedExport_isTheUsualJsonError_andSendsNoFile_evenWhenOnlyCsvIsAccepted() throws Exception {
        MockHttpServletResponse invalid = mvc.perform(get("/event-organizer/reports/bookings/export")
                .param("from", LAST.toString()).param("to", FIRST.toString())
                .accept("text/csv").header(HttpHeaders.AUTHORIZATION, organizerSession())).andReturn().getResponse();
        assertRefused(invalid, 400, "must not be after");

        // An export of this account is running: it holds the place until its rows are written.
        List<MockHttpServletResponse> second = new ArrayList<>();
        csvExports.send(CsvExports.Export.BOOKINGS, new TestingAuthenticationToken("organizer@example.com", null),
                "first.csv", out -> {
                    try {
                        second.add(mvc.perform(get("/event-organizer/reports/bookings/export").accept("text/csv")
                                .header(HttpHeaders.AUTHORIZATION, organizerSession())).andReturn().getResponse());
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                    out.append("done");
                }, new MockHttpServletResponse());
        assertRefused(second.get(0), 429, "\"errorCode\":\"EXPORT_BUSY\"");
    }

    private static void assertRefused(MockHttpServletResponse response, int status, String text) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).isNull();
        assertThat(response.getContentAsString()).contains(text);
    }

    private String organizerSession() {
        return bearer("organizer@example.com", List.of("EVENT_ORGANIZER"),
                Map.of("organizerUuid", organizer.toString()));
    }

    private static LocalDate[] window(LocalDate from, LocalDate to) {
        return new LocalDate[] {from, to};
    }

    private static String ledger(OrganizerReportService service, UUID owner, ReportEvents of, LocalDate from,
                                 LocalDate to) {
        StringBuilder out = new StringBuilder();
        try {
            service.writeBookingsCsv(owner, of, from, to, out);
        } catch (IOException e) {
            throw new AssertionError("a StringBuilder does not fail", e);
        }
        return out.toString();
    }

    // ---- the bookings -------------------------------------------------------------------

    /** Every booking at a moment of its own, a window's exact edges among them. */
    private Set<LocalDateTime> moments() {
        Set<LocalDateTime> moments = new LinkedHashSet<>(List.of(EDGE.atStartOfDay(),
                EDGE.plusDays(1).atStartOfDay().minus(1, ChronoUnit.MICROS), EDGE.plusDays(1).atStartOfDay()));
        while (moments.size() < BOOKINGS) {
            moments.add(FIRST.atStartOfDay().plus(random.nextLong(DAYS * 86_400_000_000L), ChronoUnit.MICROS));
        }
        return moments;
    }

    private Booking booking(LocalDateTime at) {
        Event event = pick(events);
        BookingStatus status = pick(BookingStatus.CONFIRMED, BookingStatus.CONFIRMED, BookingStatus.CONFIRMED,
                BookingStatus.CANCELLED, BookingStatus.CANCELLED, BookingStatus.PENDING);
        String currency = pick(null, "USD", "USD", "ZWG", "ZWG");
        BigDecimal total = money(50_000);
        BigDecimal points = pick(null, null, new BigDecimal("0.0000"), new BigDecimal("12.3456"));
        boolean confirmed = status == BookingStatus.CONFIRMED;
        Booking booking = Booking.builder()
                .userEmail("buyer@example.com")
                .phoneNumber("+26377" + (1_000_000 + random.nextInt(8_999_999)))
                .customerName(pick("Rufaro Moyo", "Dube, Carol", "=SUM(A1)", null))
                .eventId(event.id())
                .tenantUserUuid(event.organizer())
                .confirmationNumber("INN-RR-" + UUID.randomUUID().toString().substring(0, 18))
                .status(status)
                .totalAmount(total)
                .cashAmount(confirmed ? total : null)
                .pointsUsed(confirmed ? points : null)
                .promoCode(pick(null, null, "EARLY10"))
                .discountAmount(pick(null, null, new BigDecimal("4.50")))
                .currency(currency)
                .zwgPricing("ZWG".equals(currency) ? "OWN_PRICES" : null)
                .termsVersion(pick(null, 1, 2, 2, 3))
                .build();
        soldBy(booking, event, at);
        if (status == BookingStatus.CANCELLED) {
            cancel(booking, at);
        }
        booking.setItems(new ArrayList<>());
        // A booking of nothing is one row with no tickets.
        for (int place = 1, tickets = random.nextInt(5); place <= tickets; place++) {
            booking.getItems().add(ticket(booking, event, place, at));
        }
        return booking;
    }

    /** Online by the buyer, at the organizer's own counter, or by a sales agent. */
    private void soldBy(Booking booking, Event event, LocalDateTime at) {
        int how = random.nextInt(4);
        if (how < 2) {
            booking.setPaymentRail(pick(null, "INNBUCKS_CODE", "ECOCASH", "ZIMSWITCH_CARD", "PAYNOW_CARD",
                    "A_RAIL_ADDED_LATER"));
            return;
        }
        // An online sale at the counter names its seller too, and took no cash.
        booking.setPaymentRail(pick("CASH", "CASH", "CASH", "ECOCASH", null));
        if (how == 2) {
            booking.setSoldByUserUuid(UUID.randomUUID());
            booking.setSoldByName(pick("Till One", "till one", "Till Two", " ", null));
            return;
        }
        boolean both = !event.organizer().equals(organizer) || random.nextBoolean();
        booking.setSoldByUserUuid(both ? sellerForBoth : namesake);
        booking.setSoldByAgentId(both ? sellerForBothRows.get(event.organizer()) : namesakeRow);
        booking.setSoldByName(pick(renamed(at) ? "Tinotenda" : "Tino", renamed(at) ? "Tinotenda" : "Tino", null));
        booking.setAgentCommissionPercent(pick(BigDecimal.ZERO, new BigDecimal("5.00"), new BigDecimal("12.50")));
        if (booking.getStatus() != BookingStatus.PENDING) {
            booking.setAgentCommissionAmount(booking.getTotalAmount().multiply(booking.getAgentCommissionPercent())
                    .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP));
        }
    }

    private void cancel(Booking booking, LocalDateTime at) {
        CancelReason reason = "CASH".equals(booking.getPaymentRail()) && random.nextInt(4) > 0
                ? CancelReason.CASH_VOIDED
                : pick(CancelReason.EXPIRED, CancelReason.CUSTOMER_CANCELLED, CancelReason.ADMIN_REVERSED,
                        CancelReason.ORGANIZER_CANCELLED, null);
        booking.setCancelReason(reason);
        booking.setAvailabilityReleased(reason != null && !reason.resurrectable());
        if (reason == CancelReason.CASH_VOIDED) {
            // Often on another day than the sale, and sometimes after the last window.
            booking.setVoidedAt(at.plusMinutes(random.nextInt(9 * 24 * 60)));
            booking.setVoidedByName(pick("Till One", "Head office", null));
            booking.setVoidReason("Buyer changed their mind");
        }
    }

    private BookingItem ticket(Booking booking, Event event, int place, LocalDateTime at) {
        TicketType type = pick(event.types());
        Tier tier = pick(null, type.tiers().get(0), type.tiers().get(1));
        String fare = pick(null, null, null, "CHILD", "INFANT");
        BookingItem.BookingItemBuilder ticket = BookingItem.builder()
                .booking(booking)
                .seatId(UUID.randomUUID())
                .categoryId(type.id())
                .rowLabel("GA")
                .seatNumber(place)
                .categoryName(renamed(at) && type.name().equals("VIP") ? "VIP lounge" : type.name())
                .priceAtBooking("INFANT".equals(fare) ? new BigDecimal("0.00") : money(20_000))
                .priceTierId(tier == null ? null : tier.id())
                .priceTierName(tier == null ? null : renamed(at) ? tier.name() + ", extended" : tier.name())
                .ticketNumber("RR-" + UUID.randomUUID())
                .attendeeName(pick(null, null, "Tendai Ncube", " Ncube, \"TN\" ", ""))
                .addOns(addOns(event, at))
                .answersCiphertext(answers(at))
                .isActive(booking.getStatus() != BookingStatus.CANCELLED);
        if (fare != null) {
            ticket.fareType(fare).fareName(fare.equals("CHILD") ? "Child" : "Infant on a lap")
                    .placeTaken(fare.equals("CHILD"));
        }
        if (random.nextInt(6) == 0) {
            ticket.seatingBlockId(UUID.randomUUID()).seatingSection("N1").seatKey("N1:A:" + place)
                    .seatingGates(List.of(new SeatingGateDTO("G3", "Gate 3")));
        }
        return ticket.build();
    }

    private List<BookingAddOnDTO> addOns(Event event, LocalDateTime at) {
        List<BookingAddOnDTO> bought = new ArrayList<>();
        if (random.nextInt(3) == 0) {
            bought.add(new BookingAddOnDTO(event.parking(), renamed(at) ? "Parking pass" : "Parking",
                    renamed(at) ? new BigDecimal("6.50") : new BigDecimal("5.00")));
        }
        if (random.nextInt(4) == 0) {
            bought.add(new BookingAddOnDTO(event.lunch(), "Lunch", new BigDecimal("8.25")));
        }
        return bought;
    }

    /** Sealed, as a checkout stores them; a question's label changes on the way. */
    private String answers(LocalDateTime at) {
        if (random.nextInt(3) == 0) {
            return null;
        }
        return answersCipher.encrypt("""
                [{"questionId":"%s","label":"%s","type":"CHOICE","value":"%s"},
                 {"questionId":"%s","label":"I accept the risk","type":"CHECKBOX","value":"%s"}]
                """.formatted(size, renamed(at) ? "T-shirt size" : "Shirt", pick("S", "M", "M", "L"), waiver,
                random.nextBoolean()));
    }

    private AgentCashHandover handover(UUID agentRow, UUID eventId, String currency, int day) {
        return AgentCashHandover.builder().organizerUuid(organizer).agentId(agentRow).eventId(eventId)
                .amount(money(9_000).add(BigDecimal.ONE)).currency(currency)
                .receivedAt(FIRST.plusDays(day).atTime(17, 0)).recordedBy("organizer@example.com")
                .createdAt(FIRST.plusDays(day).atTime(17, 5)).build();
    }

    private static boolean renamed(LocalDateTime at) {
        return !at.toLocalDate().isBefore(RENAMED);
    }

    /** 0.00 to {@code cents} cents. */
    private BigDecimal money(int cents) {
        return BigDecimal.valueOf(random.nextInt(cents + 1), 2);
    }

    @SafeVarargs
    private <T> T pick(T... of) {
        return of[random.nextInt(of.length)];
    }

    private <T> T pick(List<T> of) {
        return of.get(random.nextInt(of.size()));
    }
}
