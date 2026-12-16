package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.config.InvoiceMetrics;
import com.innbucks.bookingservice.dto.invoice.InvoiceResponse;
import com.innbucks.bookingservice.dto.invoice.InvoiceSummaryResponse;
import com.innbucks.bookingservice.entity.EventInvoice;
import com.innbucks.bookingservice.entity.EventInvoice.InvoiceStatus;
import com.innbucks.bookingservice.exception.BookingConflictException;
import com.innbucks.bookingservice.exception.NotFoundException;
import com.innbucks.bookingservice.repository.EventInvoiceRepository;
import com.innbucks.bookingservice.repository.InvoiceAggregationRepository;
import com.innbucks.bookingservice.repository.projection.InvoiceStatusAggregate;
import com.innbucks.bookingservice.repository.projection.OrganizerEventRevenueRow;
import com.innbucks.bookingservice.repository.projection.OrganizerEventTicketRow;
import com.innbucks.bookingservice.service.InvoiceCalculations.BillingPeriod;
import com.innbucks.bookingservice.service.InvoiceGenerator.EventRevenueLine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InvoiceServiceTest {

    private InvoiceAggregationRepository aggregation;
    private EventInvoiceRepository invoices;
    private InvoiceGenerator generator;
    private InvoiceMetrics metrics;
    private EventServiceClient eventServiceClient;
    private InvoiceService service;

    private final UUID organizer = UUID.randomUUID();
    private final LocalDate start = LocalDate.of(2026, 5, 1);
    private final LocalDate end = LocalDate.of(2026, 5, 31);

    @BeforeEach
    void setUp() {
        aggregation = mock(InvoiceAggregationRepository.class);
        invoices = mock(EventInvoiceRepository.class);
        generator = mock(InvoiceGenerator.class);
        metrics = mock(InvoiceMetrics.class);
        eventServiceClient = mock(EventServiceClient.class);
        service = new InvoiceService(aggregation, invoices, generator, metrics,
                mock(InvoiceNotifier.class), eventServiceClient, "tok", "USD");
    }

    // -- Event-completion billing -------------------------------------------
    // An organizer is invoiced AFTER their event has run, so the period selects
    // on the EVENT's end date and the bookings are taken whenever they sold.

    private static ApiResult<List<UUID>> endedEvents(List<UUID> ids) {
        return ApiResult.<List<UUID>>builder().code("200").message("ok").data(ids).build();
    }

    @Test
    void endedEvents_billsEveryConfirmedBooking_whenEVERitSold() {
        UUID event = UUID.randomUUID();
        when(eventServiceClient.eventIdsEndedBetween(any(), any(), eq("tok")))
                .thenReturn(endedEvents(List.of(event)));
        when(aggregation.aggregateConfirmedRevenueForEvents(null, List.of(event)))
                .thenReturn(List.of(revenueRow(organizer, event, 3, "300.00")));
        when(aggregation.aggregateTicketCountsForEvents(null, List.of(event)))
                .thenReturn(List.of(ticketRow(organizer, event, 5)));

        var lines = service.aggregateLinesForEndedEvents(null, start, end);

        assertThat(lines).isPresent();
        assertThat(lines.get().get(organizer)).singleElement()
                .satisfies(l -> {
                    assertThat(l.eventId()).isEqualTo(event);
                    assertThat(l.grossSales()).isEqualByComparingTo("300.00");
                    assertThat(l.ticketsSold()).isEqualTo(5);
                });
        // No sale-date window is passed: a ticket bought months before the event
        // still belongs to the event's invoice. Passing one is the bug this replaced.
        verify(aggregation, never()).aggregateConfirmedRevenue(any(), any(), any());
    }

    /**
     * The distinction that bills money. An empty LIST means "asked, nothing
     * ended" and is allowed to produce (no) invoices; a NULL payload means
     * event-service could not be asked, and must abort the whole period.
     * Collapsing them would let one failed S2S call issue a period's invoices
     * with its completed events missing — and the (organizer, period) unique key
     * makes that under-billing permanent, since a later run finds the period
     * already invoiced.
     */
    @Test
    void endedEvents_returnsEmptyOptional_whenEventServiceCannotBeAsked() {
        when(eventServiceClient.eventIdsEndedBetween(any(), any(), eq("tok")))
                .thenReturn(ApiResult.<List<UUID>>builder().code("503").message("down").data(null).build());

        assertThat(service.aggregateLinesForEndedEvents(null, start, end))
                .as("a period whose ended events are unknown must be skipped, never billed as empty")
                .isEmpty();

        verify(aggregation, never()).aggregateConfirmedRevenueForEvents(any(), any());
    }

    @Test
    void endedEvents_returnsEmptyOptional_whenTheCallThrows() {
        when(eventServiceClient.eventIdsEndedBetween(any(), any(), eq("tok")))
                .thenThrow(new RuntimeException("connect timed out"));

        assertThat(service.aggregateLinesForEndedEvents(null, start, end)).isEmpty();
        verify(aggregation, never()).aggregateConfirmedRevenueForEvents(any(), any());
    }

    /**
     * No events ended is a real, billable answer meaning "nobody owes anything"
     * — distinct from the failures above. It must NOT reach the aggregation
     * query either, because `IN ()` is invalid SQL.
     */
    @Test
    void endedEvents_noEventsEnded_isAnEmptyMapNotAFailure_andSkipsTheQuery() {
        when(eventServiceClient.eventIdsEndedBetween(any(), any(), eq("tok")))
                .thenReturn(endedEvents(List.of()));

        var lines = service.aggregateLinesForEndedEvents(null, start, end);

        assertThat(lines).isPresent();
        assertThat(lines.get()).isEmpty();
        verify(aggregation, never()).aggregateConfirmedRevenueForEvents(any(), any());
    }

    @Test
    void markPaid_setsStatusAndTimestamp() {
        EventInvoice inv = issued(UUID.randomUUID());
        when(invoices.findById(inv.getId())).thenReturn(Optional.of(inv));
        when(invoices.save(any(EventInvoice.class))).thenAnswer(i -> i.getArgument(0));

        InvoiceResponse resp = service.markPaid(inv.getId());

        assertThat(resp.status()).isEqualTo("PAID");
        assertThat(inv.getPaidAt()).isNotNull();
        verify(metrics).incPaid();
    }

    @Test
    void markPaid_isIdempotentOnAlreadyPaid() {
        EventInvoice inv = issued(UUID.randomUUID());
        inv.setStatus(InvoiceStatus.PAID);
        when(invoices.findById(inv.getId())).thenReturn(Optional.of(inv));

        InvoiceResponse resp = service.markPaid(inv.getId());

        assertThat(resp.status()).isEqualTo("PAID");
        verify(invoices, never()).save(any());
        verify(metrics, never()).incPaid();
    }

    @Test
    void markPaid_rejectsCancelledInvoice() {
        EventInvoice inv = issued(UUID.randomUUID());
        inv.setStatus(InvoiceStatus.CANCELLED);
        when(invoices.findById(inv.getId())).thenReturn(Optional.of(inv));

        assertThatThrownBy(() -> service.markPaid(inv.getId()))
                .isInstanceOf(BookingConflictException.class)
                .hasMessageContaining("cancelled");
    }

    @Test
    void cancel_rejectsPaidInvoice() {
        EventInvoice inv = issued(UUID.randomUUID());
        inv.setStatus(InvoiceStatus.PAID);
        when(invoices.findById(inv.getId())).thenReturn(Optional.of(inv));

        assertThatThrownBy(() -> service.cancel(inv.getId()))
                .isInstanceOf(BookingConflictException.class)
                .hasMessageContaining("paid");
    }

    @Test
    void getById_withOrganizerScope_missIs404_andDoesNotLeak() {
        UUID id = UUID.randomUUID();
        when(invoices.findByIdAndOrganizerUuid(id, organizer)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getById(id, organizer))
                .isInstanceOf(NotFoundException.class);
        // Scoped lookup used — never the unscoped findById.
        verify(invoices, never()).findById(id);
    }

    @Test
    void summary_splitsOutstandingFromPaid() {
        // Build the mocks BEFORE the outer when() — stubbing them inside the
        // thenReturn(...) argument would nest stubbing and trip UnfinishedStubbing.
        List<InvoiceStatusAggregate> rows = List.of(
                aggregate(InvoiceStatus.ISSUED, 2, "200.00"),
                aggregate(InvoiceStatus.OVERDUE, 1, "100.00"),
                aggregate(InvoiceStatus.PAID, 5, "500.00"),
                aggregate(InvoiceStatus.CANCELLED, 1, "50.00"));
        when(invoices.summariseByStatus()).thenReturn(rows);

        InvoiceSummaryResponse s = service.summary();

        assertThat(s.totalInvoices()).isEqualTo(9);
        assertThat(s.issuedCount()).isEqualTo(2);
        assertThat(s.overdueCount()).isEqualTo(1);
        assertThat(s.paidCount()).isEqualTo(5);
        assertThat(s.cancelledCount()).isEqualTo(1);
        assertThat(s.outstandingAmount()).isEqualByComparingTo("300.00"); // issued + overdue
        assertThat(s.paidAmount()).isEqualByComparingTo("500.00");
        assertThat(s.totalBilled()).isEqualByComparingTo("850.00");
    }

    @Test
    void generateForPeriod_aggregatesAndDelegatesPerOrganizer() {
        UUID event = UUID.randomUUID();
        // Build projection mocks before the when() to avoid nested stubbing.
        OrganizerEventRevenueRow revenue = revenueRow(organizer, event, 2, "150.00");
        OrganizerEventTicketRow tickets = ticketRow(organizer, event, 3);
        EventInvoice generatedInvoice = issued(UUID.randomUUID());
        when(aggregation.aggregateConfirmedRevenue(eq(null), any(), any())).thenReturn(List.of(revenue));
        when(aggregation.aggregateTicketCounts(eq(null), any(), any())).thenReturn(List.of(tickets));
        when(generator.generate(eq(organizer), eq(start), eq(end), eq("USD"), any()))
                .thenReturn(Optional.of(generatedInvoice));

        List<InvoiceResponse> result = service.generateForPeriod(null, start, end);

        assertThat(result).hasSize(1);
        verify(metrics).incGenerated(any(), eq("USD"));
    }

    // -- Scheduled generation: never a day twice ------------------------------
    // The exact (organizer, period) key cannot see a monthly invoice and a
    // weekly one covering the same days, which is what an organizer whose
    // cycle changes would otherwise get once the scheduler looks back over
    // several periods.

    private static final LocalDate OCT_31 = LocalDate.of(2026, 10, 31);
    private static final BillingPeriod WEEK_26_OCT = new BillingPeriod(LocalDate.of(2026, 10, 26), LocalDate.of(2026, 11, 1));
    private static final BillingPeriod NOVEMBER = new BillingPeriod(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

    private final List<EventRevenueLine> wholePeriodLines =
            List.of(new EventRevenueLine(UUID.randomUUID(), 3, 3, new BigDecimal("300.00")));

    @Test
    void generateScheduled_noInvoiceOverlaps_billsTheWholePeriod_withTheSchedulersLines() {
        BillingPeriod week = new BillingPeriod(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 8));
        EventInvoice invoice = issued(UUID.randomUUID());
        when(invoices.findLatestOverlappingPeriodEnd(organizer, week.start(), week.endInclusive(), "USD"))
                .thenReturn(Optional.empty());
        when(generator.generate(organizer, week.start(), week.endInclusive(), "USD", wholePeriodLines))
                .thenReturn(Optional.of(invoice));

        assertThat(service.generateScheduled(organizer, week, wholePeriodLines)).contains(invoice);
        verify(eventServiceClient, never()).eventIdsEndedBetween(any(), any(), any());
    }

    @Test
    void generateScheduled_alreadyInvoicedThroughThePeriodEnd_isSkipped_withoutAskingEventService() {
        // November is on a monthly invoice; the organizer has since moved to WEEKLY.
        when(invoices.findLatestOverlappingPeriodEnd(organizer, WEEK_26_OCT.start(), WEEK_26_OCT.endInclusive(), "USD"))
                .thenReturn(Optional.of(LocalDate.of(2026, 11, 30)));

        assertThat(service.generateScheduled(organizer, WEEK_26_OCT, wholePeriodLines)).isEmpty();

        verify(generator, never()).generate(any(), any(), any(), any(), any());
        verify(eventServiceClient, never()).eventIdsEndedBetween(any(), any(), any());
        verify(metrics).incGenerationSkipped();
    }

    @Test
    void generateScheduled_movedFromMonthlyToWeekly_billsOnlyTheDaysAfterTheMonthlyInvoice() {
        // October is on a monthly invoice, so of the week 26 Oct - 1 Nov only
        // 1 Nov is unbilled, and only the events that ended that day count.
        UUID endedOn1Nov = UUID.randomUUID();
        when(invoices.findLatestOverlappingPeriodEnd(organizer, WEEK_26_OCT.start(), WEEK_26_OCT.endInclusive(), "USD"))
                .thenReturn(Optional.of(OCT_31));
        when(eventServiceClient.eventIdsEndedBetween("2026-11-01T00:00", "2026-11-02T00:00", "tok"))
                .thenReturn(endedEvents(List.of(endedOn1Nov)));
        OrganizerEventRevenueRow revenue = revenueRow(organizer, endedOn1Nov, 1, "40.00");
        OrganizerEventTicketRow tickets = ticketRow(organizer, endedOn1Nov, 2);
        when(aggregation.aggregateConfirmedRevenueForEvents(organizer, List.of(endedOn1Nov))).thenReturn(List.of(revenue));
        when(aggregation.aggregateTicketCountsForEvents(organizer, List.of(endedOn1Nov))).thenReturn(List.of(tickets));
        List<EventRevenueLine> rest = List.of(new EventRevenueLine(endedOn1Nov, 1, 2, new BigDecimal("40.00"), "USD"));
        EventInvoice invoice = issued(UUID.randomUUID());
        when(generator.generate(organizer, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 1), "USD", rest))
                .thenReturn(Optional.of(invoice));

        assertThat(service.generateScheduled(organizer, WEEK_26_OCT, wholePeriodLines)).contains(invoice);
        verify(generator, never()).generate(organizer, WEEK_26_OCT.start(), WEEK_26_OCT.endInclusive(), "USD", wholePeriodLines);
    }

    @Test
    void generateScheduled_movedFromWeeklyToMonthly_billsTheMonthFromTheDayAfterTheLastWeeklyInvoice() {
        UUID endedLater = UUID.randomUUID();
        when(invoices.findLatestOverlappingPeriodEnd(organizer, NOVEMBER.start(), NOVEMBER.endInclusive(), "USD"))
                .thenReturn(Optional.of(LocalDate.of(2026, 11, 8))); // weekly invoices up to 2-8 Nov
        when(eventServiceClient.eventIdsEndedBetween("2026-11-09T00:00", "2026-12-01T00:00", "tok"))
                .thenReturn(endedEvents(List.of(endedLater)));
        OrganizerEventRevenueRow revenue = revenueRow(organizer, endedLater, 2, "120.00");
        OrganizerEventTicketRow tickets = ticketRow(organizer, endedLater, 2);
        when(aggregation.aggregateConfirmedRevenueForEvents(organizer, List.of(endedLater))).thenReturn(List.of(revenue));
        when(aggregation.aggregateTicketCountsForEvents(organizer, List.of(endedLater))).thenReturn(List.of(tickets));
        EventInvoice invoice = issued(UUID.randomUUID());
        when(generator.generate(eq(organizer), eq(LocalDate.of(2026, 11, 9)), eq(NOVEMBER.endInclusive()), eq("USD"), any()))
                .thenReturn(Optional.of(invoice));

        assertThat(service.generateScheduled(organizer, NOVEMBER, wholePeriodLines)).contains(invoice);
        verify(generator).generate(organizer, LocalDate.of(2026, 11, 9), NOVEMBER.endInclusive(), "USD",
                List.of(new EventRevenueLine(endedLater, 2, 2, new BigDecimal("120.00"), "USD")));
    }

    @Test
    void generateScheduled_partlyInvoiced_butEventServiceCannotBeAsked_isSkippedUntilTheNextRun() {
        when(invoices.findLatestOverlappingPeriodEnd(organizer, WEEK_26_OCT.start(), WEEK_26_OCT.endInclusive(), "USD"))
                .thenReturn(Optional.of(OCT_31));
        when(eventServiceClient.eventIdsEndedBetween(any(), any(), any()))
                .thenThrow(new RuntimeException("event-service unreachable"));

        assertThat(service.generateScheduled(organizer, WEEK_26_OCT, wholePeriodLines)).isEmpty();

        // Never the whole week: that would bill 26-31 Oct a second time.
        verify(generator, never()).generate(any(), any(), any(), any(), any());
    }

    // -- TIC-180: one invoice per currency ---------------------------------------

    @Test
    void aggregateLines_foldsTheCurrencylessRowsIntoTheCells_andKeepsZwgApart() {
        UUID event = UUID.randomUUID();
        List<OrganizerEventRevenueRow> revenue = List.of(
                revenueRow(organizer, event, 2, "100.00", null),
                revenueRow(organizer, event, 1, "50.00", "USD"),
                revenueRow(organizer, event, 1, "3040.00", "ZWG"));
        List<OrganizerEventTicketRow> tickets = List.of(
                ticketRow(organizer, event, 3, null), ticketRow(organizer, event, 1, "USD"),
                ticketRow(organizer, event, 2, "ZWG"));
        when(aggregation.aggregateConfirmedRevenue(eq(null), any(), any())).thenReturn(revenue);
        when(aggregation.aggregateTicketCounts(eq(null), any(), any())).thenReturn(tickets);

        assertThat(service.aggregateLines(null, start, end).get(organizer)).containsExactly(
                new EventRevenueLine(event, 3, 4, new BigDecimal("150.00"), "USD"),
                new EventRevenueLine(event, 1, 2, new BigDecimal("3040.00"), "ZWG"));
    }

    @Test
    void generateForPeriod_billsEachCurrencyOnItsOwnInvoice_usdFirst() {
        UUID event = UUID.randomUUID();
        OrganizerEventRevenueRow zwgRevenue = revenueRow(organizer, event, 1, "3040.00", "ZWG");
        OrganizerEventRevenueRow usdRevenue = revenueRow(organizer, event, 2, "150.00", "USD");
        when(aggregation.aggregateConfirmedRevenue(eq(null), any(), any())).thenReturn(List.of(zwgRevenue, usdRevenue));
        when(aggregation.aggregateTicketCounts(eq(null), any(), any())).thenReturn(List.of());
        EventInvoice usd = issued(UUID.randomUUID());
        EventInvoice zwg = issued(UUID.randomUUID());
        zwg.setCurrency("ZWG");
        when(generator.generate(eq(organizer), eq(start), eq(end), eq("USD"), any())).thenReturn(Optional.of(usd));
        when(generator.generate(eq(organizer), eq(start), eq(end), eq("ZWG"), any())).thenReturn(Optional.of(zwg));

        List<InvoiceResponse> result = service.generateForPeriod(null, start, end);

        assertThat(result).extracting(InvoiceResponse::currency).containsExactly("USD", "ZWG");
        verify(generator).generate(organizer, start, end, "USD",
                List.of(new EventRevenueLine(event, 2, 0, new BigDecimal("150.00"), "USD")));
        verify(generator).generate(organizer, start, end, "ZWG",
                List.of(new EventRevenueLine(event, 1, 0, new BigDecimal("3040.00"), "ZWG")));
        verify(metrics).incGenerated(any(), eq("ZWG"));
    }

    @Test
    void generateScheduled_aUsdInvoiceNeverCoversZwgDays() {
        BillingPeriod week = new BillingPeriod(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 8));
        EventRevenueLine usdLine = new EventRevenueLine(UUID.randomUUID(), 1, 1, new BigDecimal("100.00"), "USD");
        EventRevenueLine zwgLine = new EventRevenueLine(UUID.randomUUID(), 1, 1, new BigDecimal("3040.00"), "ZWG");
        when(invoices.findLatestOverlappingPeriodEnd(organizer, week.start(), week.endInclusive(), "USD"))
                .thenReturn(Optional.of(week.endInclusive()));
        when(invoices.findLatestOverlappingPeriodEnd(organizer, week.start(), week.endInclusive(), "ZWG"))
                .thenReturn(Optional.empty());
        EventInvoice zwg = issued(UUID.randomUUID());
        when(generator.generate(organizer, week.start(), week.endInclusive(), "ZWG", List.of(zwgLine)))
                .thenReturn(Optional.of(zwg));

        assertThat(service.generateScheduled(organizer, week, List.of(usdLine, zwgLine))).containsExactly(zwg);
        verify(generator, never()).generate(any(), any(), any(), eq("USD"), any());
        verify(eventServiceClient, never()).eventIdsEndedBetween(any(), any(), any());
    }

    @Test
    void summary_topLevelIsUsdOnly_andEachCurrencyIsListedApart() {
        List<InvoiceStatusAggregate> rows = List.of(
                aggregate(InvoiceStatus.ISSUED, 2, "200.00"),
                aggregate(InvoiceStatus.PAID, 5, "500.00"),
                aggregate(InvoiceStatus.ISSUED, 1, "349.60", "ZWG"),
                aggregate(InvoiceStatus.PAID, 3, "1048.80", "ZWG"));
        when(invoices.summariseByStatus()).thenReturn(rows);

        InvoiceSummaryResponse s = service.summary();

        assertThat(s.currency()).isEqualTo("USD");
        assertThat(s.totalInvoices()).isEqualTo(7);
        assertThat(s.totalBilled()).isEqualByComparingTo("700.00");
        assertThat(s.outstandingAmount()).isEqualByComparingTo("200.00");
        assertThat(s.currencies()).extracting(InvoiceSummaryResponse.CurrencySummary::currency)
                .containsExactly("USD", "ZWG");
        InvoiceSummaryResponse.CurrencySummary zwg = s.currencies().get(1);
        assertThat(zwg.totalInvoices()).isEqualTo(4);
        assertThat(zwg.outstandingAmount()).isEqualByComparingTo("349.60");
        assertThat(zwg.paidAmount()).isEqualByComparingTo("1048.80");
    }

    private EventInvoice issued(UUID id) {
        return EventInvoice.builder()
                .id(id)
                .invoiceNumber("INV-2026-000001")
                .organizerUuid(organizer)
                .periodStart(start).periodEnd(end)
                .status(InvoiceStatus.ISSUED)
                .currency("USD")
                .confirmedBookings(1).ticketsSold(1)
                .grossSales(new BigDecimal("100.00"))
                .commissionRate(new BigDecimal("10.0"))
                .commissionAmount(new BigDecimal("10.00"))
                .taxRate(new BigDecimal("15.0"))
                .taxAmount(new BigDecimal("1.50"))
                .totalAmount(new BigDecimal("11.50"))
                .issuedAt(LocalDateTime.of(2026, 6, 1, 1, 30))
                .dueAt(LocalDateTime.of(2026, 6, 15, 1, 30))
                .build();
    }

    // Projections are interfaces — implement them as plain objects rather than
    // Mockito mocks, so building several inside a List doesn't nest stubbing.
    private static InvoiceStatusAggregate aggregate(InvoiceStatus status, long count, String total) {
        return aggregate(status, count, total, "USD");
    }

    private static InvoiceStatusAggregate aggregate(InvoiceStatus status, long count, String total, String currency) {
        BigDecimal totalAmount = new BigDecimal(total);
        return new InvoiceStatusAggregate() {
            public String getCurrency() {
                return currency;
            }

            public InvoiceStatus getStatus() {
                return status;
            }

            public long getCount() {
                return count;
            }

            public BigDecimal getTotal() {
                return totalAmount;
            }
        };
    }

    private static OrganizerEventRevenueRow revenueRow(UUID org, UUID event, long bookings, String gross) {
        return revenueRow(org, event, bookings, gross, null);
    }

    private static OrganizerEventRevenueRow revenueRow(UUID org, UUID event, long bookings, String gross,
                                                       String currency) {
        BigDecimal grossSales = new BigDecimal(gross);
        return new OrganizerEventRevenueRow() {
            public String getCurrency() {
                return currency;
            }

            public UUID getOrganizerUuid() {
                return org;
            }

            public UUID getEventId() {
                return event;
            }

            public long getConfirmedBookings() {
                return bookings;
            }

            public BigDecimal getGrossSales() {
                return grossSales;
            }
        };
    }

    private static OrganizerEventTicketRow ticketRow(UUID org, UUID event, long tickets) {
        return ticketRow(org, event, tickets, null);
    }

    private static OrganizerEventTicketRow ticketRow(UUID org, UUID event, long tickets, String currency) {
        return new OrganizerEventTicketRow() {
            public String getCurrency() {
                return currency;
            }

            public UUID getOrganizerUuid() {
                return org;
            }

            public UUID getEventId() {
                return event;
            }

            public long getTicketsSold() {
                return tickets;
            }
        };
    }
}
