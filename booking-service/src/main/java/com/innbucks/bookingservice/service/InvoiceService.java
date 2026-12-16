package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.config.InvoiceMetrics;
import com.innbucks.bookingservice.dto.invoice.InvoiceLineItemResponse;
import com.innbucks.bookingservice.dto.invoice.InvoiceResponse;
import com.innbucks.bookingservice.dto.invoice.InvoiceSummaryResponse;
import com.innbucks.bookingservice.dto.invoice.PageResponse;
import com.innbucks.bookingservice.entity.EventInvoice;
import com.innbucks.bookingservice.entity.EventInvoice.InvoiceStatus;
import com.innbucks.bookingservice.exception.BadRequestException;
import com.innbucks.bookingservice.exception.BookingConflictException;
import com.innbucks.bookingservice.exception.NotFoundException;
import com.innbucks.bookingservice.repository.EventInvoiceRepository;
import com.innbucks.bookingservice.repository.InvoiceAggregationRepository;
import com.innbucks.bookingservice.repository.projection.InvoiceStatusAggregate;
import com.innbucks.bookingservice.repository.projection.OrganizerEventRevenueRow;
import com.innbucks.bookingservice.repository.projection.OrganizerEventTicketRow;
import com.innbucks.bookingservice.service.InvoiceCalculations.BillingPeriod;
import com.innbucks.bookingservice.service.InvoiceGenerator.EventRevenueLine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates event-organizer invoicing: aggregates confirmed ticket revenue
 * into per-organizer line sets, drives idempotent generation (via
 * {@link InvoiceGenerator}, one transaction per organizer), and serves the
 * read + lifecycle (mark-paid / cancel / overdue-sweep) operations.
 *
 * <p><b>An organizer is billed AFTER their event has run</b>, not in the month
 * its tickets happened to sell. The scheduled path selects on the EVENT's end
 * date ({@link #aggregateLinesForEndedEvents}); a ticket sold in July for a
 * November event belongs to November's invoice. Billing on sale date charged
 * commission for an outcome that had not happened and could still be undone —
 * an organizer could be invoiced in September for an event in the new year.
 *
 * <p>This also all but removes the credit-note gap below. Only CONFIRMED
 * bookings count, so a refund excludes itself from the aggregate, but an invoice
 * SNAPSHOTS its numbers and a refund landing after generation was never
 * retro-applied. Billing after the event — plus
 * {@code app.invoicing.settle-grace-days} before the period is cut — means the
 * refund window has effectively closed by the time the invoice exists, so the
 * case is rare rather than routine. It is not eliminated: a refund issued long
 * after an event still needs a credit note, which remains deferred.
 *
 * <p>The explicit-period admin path ({@link #generateForPeriod}) still scopes on
 * booking {@code createdAt}, because an operator naming a date range means a
 * SALES window. Keep the two paths distinct.
 *
 * <p><b>One invoice per currency (TIC-180).</b> A booking paid in ZWG carries
 * ZWG amounts, and commission on ZWG sales is billed in ZWG (owner decision,
 * 2026-12-16). Lines are aggregated per (organizer, event, currency); each
 * organizer gets one invoice per currency with billable commission, keyed
 * {@code (organizer, period, currency)}; the "never a day twice" rule is
 * applied per currency. A USD-only organizer's invoice is exactly as before.
 */
@Service
@Slf4j
public class InvoiceService {

    /** Guards an explicit admin period against an absurd unbounded span. */
    private static final int MAX_PERIOD_DAYS = 366;

    private final InvoiceAggregationRepository aggregation;
    private final EventInvoiceRepository invoices;
    private final InvoiceGenerator generator;
    private final InvoiceMetrics metrics;
    private final InvoiceNotifier invoiceNotifier;
    private final EventServiceClient eventServiceClient;
    private final String internalToken;
    private final String cellCurrency;

    public InvoiceService(InvoiceAggregationRepository aggregation,
                          EventInvoiceRepository invoices,
                          InvoiceGenerator generator,
                          InvoiceMetrics metrics,
                          InvoiceNotifier invoiceNotifier,
                          EventServiceClient eventServiceClient,
                          @Value("${innbucks.internal-api-token:}") String internalToken,
                          @Value("${innbucks.currency:USD}") String cellCurrency) {
        this.aggregation = aggregation;
        this.invoices = invoices;
        this.generator = generator;
        this.metrics = metrics;
        this.invoiceNotifier = invoiceNotifier;
        this.eventServiceClient = eventServiceClient;
        this.internalToken = internalToken == null ? "" : internalToken;
        this.cellCurrency = ReportCurrencies.cell(cellCurrency);
    }

    /**
     * The billable lines for every event that ENDED in {@code [periodStart,
     * periodEnd]} — the unit of event-completion billing.
     *
     * <p>Returns {@link Optional#empty()} when event-service could not be asked,
     * and that distinction is the whole safety of this method. An empty LIST is
     * "no events ended, bill nobody"; an empty OPTIONAL is "we don't know what
     * ended". Collapsing the two would let one failed S2S call issue a period's
     * invoices with its completed events missing — and because an invoice is
     * idempotency-keyed on (organizer, period), that under-billing could never
     * be corrected by a later run. Skipping costs a day: the scheduler tries
     * the period again daily for {@code app.invoicing.catch-up-days}.
     *
     * <p>Note there is NO date filter on the bookings themselves: a ticket sold
     * in July for a November event belongs to November's invoice. Filtering by
     * sale date as well is precisely the bug this replaced.
     */
    public Optional<Map<UUID, List<EventRevenueLine>>> aggregateLinesForEndedEvents(
            UUID organizerFilter, LocalDate periodStart, LocalDate periodEnd) {

        LocalDateTime from = periodStart.atStartOfDay();
        LocalDateTime to = periodEnd.plusDays(1).atStartOfDay();

        List<UUID> endedEventIds;
        try {
            var response = eventServiceClient.eventIdsEndedBetween(from.toString(), to.toString(), internalToken);
            endedEventIds = response == null ? null : response.getData();
        } catch (Exception e) {
            log.warn("Could not resolve events ended in [{}, {}) — skipping invoice generation for this period: {}",
                    from, to, e.toString());
            return Optional.empty();
        }
        if (endedEventIds == null) {
            log.warn("event-service did not answer which events ended in [{}, {}) "
                    + "— skipping invoice generation for this period", from, to);
            return Optional.empty();
        }
        if (endedEventIds.isEmpty()) {
            log.info("No events ended in [{}, {}) — nothing to invoice", from, to);
            return Optional.of(Map.of());
        }

        // IN () is invalid SQL, so the empty case short-circuits above rather
        // than reaching the query.
        List<OrganizerEventRevenueRow> revenueRows =
                aggregation.aggregateConfirmedRevenueForEvents(organizerFilter, endedEventIds);
        List<OrganizerEventTicketRow> ticketRows =
                aggregation.aggregateTicketCountsForEvents(organizerFilter, endedEventIds);

        Map<UUID, List<EventRevenueLine>> byOrganizer = toLines(revenueRows, ticketRows);
        log.info("{} event(s) ended in [{}, {}): {} organizer(s) with billable revenue",
                endedEventIds.size(), from, to, byOrganizer.size());
        return Optional.of(byOrganizer);
    }

    // ------------------------------------------------------------------
    // Generation
    // ------------------------------------------------------------------

    /**
     * Generate invoices for an explicit period (admin on-demand). {@code organizerFilter}
     * null spans every organizer with billable revenue in the window; a value scopes to
     * one. Idempotent + per-organizer isolated.
     */
    public List<InvoiceResponse> generateForPeriod(UUID organizerFilter, LocalDate periodStart, LocalDate periodEnd) {
        validatePeriod(periodStart, periodEnd);
        Map<UUID, List<EventRevenueLine>> byOrganizer = aggregateLines(organizerFilter, periodStart, periodEnd);
        List<InvoiceResponse> generated = new ArrayList<>();
        for (Map.Entry<UUID, List<EventRevenueLine>> entry : byOrganizer.entrySet()) {
            generateOne(entry.getKey(), periodStart, periodEnd, entry.getValue())
                    .forEach(inv -> generated.add(toResponse(inv, true)));
        }
        log.info("Generated {} invoice(s) for period {}..{} (organizerFilter={})",
                generated.size(), periodStart, periodEnd, organizerFilter);
        return generated;
    }

    /**
     * Aggregate CONFIRMED revenue in [periodStart, periodEnd] into per-organizer,
     * per-event lines. Two GROUP BYs (money + ticket count) merged by (organizer,
     * event) — see {@link InvoiceAggregationRepository} for why they're separate.
     */
    public Map<UUID, List<EventRevenueLine>> aggregateLines(UUID organizerFilter,
                                                            LocalDate periodStart, LocalDate periodEnd) {
        LocalDateTime start = periodStart.atStartOfDay();
        LocalDateTime end = periodEnd.plusDays(1).atStartOfDay();

        List<OrganizerEventRevenueRow> revenueRows = aggregation.aggregateConfirmedRevenue(organizerFilter, start, end);
        List<OrganizerEventTicketRow> ticketRows = aggregation.aggregateTicketCounts(organizerFilter, start, end);
        return toLines(revenueRows, ticketRows);
    }

    /**
     * Merges the money rows and the ticket-count rows into per-organizer lines,
     * one per (event, currency). A row with no currency (bookings made before
     * V50) is the cell's, so it is folded into the cell currency's line for the
     * same event: the queries group by the STORED value, which can be NULL and
     * "USD" for one event.
     */
    private Map<UUID, List<EventRevenueLine>> toLines(List<OrganizerEventRevenueRow> revenueRows,
                                                      List<OrganizerEventTicketRow> ticketRows) {
        Map<String, Long> ticketsByKey = new LinkedHashMap<>();
        for (OrganizerEventTicketRow t : ticketRows) {
            ticketsByKey.merge(key(t.getOrganizerUuid(), t.getEventId(), currencyOf(t.getCurrency())),
                    t.getTicketsSold(), Long::sum);
        }
        record Acc(UUID organizerUuid, UUID eventId, String currency, long[] bookings, BigDecimal[] gross) { }
        Map<String, Acc> merged = new LinkedHashMap<>();
        for (OrganizerEventRevenueRow r : revenueRows) {
            String cur = currencyOf(r.getCurrency());
            Acc acc = merged.computeIfAbsent(key(r.getOrganizerUuid(), r.getEventId(), cur),
                    k -> new Acc(r.getOrganizerUuid(), r.getEventId(), cur, new long[1],
                            new BigDecimal[] {BigDecimal.ZERO}));
            acc.bookings()[0] += r.getConfirmedBookings();
            acc.gross()[0] = acc.gross()[0].add(r.getGrossSales() == null ? BigDecimal.ZERO : r.getGrossSales());
        }
        Map<UUID, List<EventRevenueLine>> byOrganizer = new LinkedHashMap<>();
        merged.forEach((k, acc) -> byOrganizer.computeIfAbsent(acc.organizerUuid(), o -> new ArrayList<>())
                .add(new EventRevenueLine(acc.eventId(), acc.bookings()[0], ticketsByKey.getOrDefault(k, 0L),
                        acc.gross()[0], acc.currency())));
        return byOrganizer;
    }

    private String currencyOf(String stored) {
        return ReportCurrencies.normalize(stored, cellCurrency);
    }

    /** The lines by currency, the cell's first. */
    private Map<String, List<EventRevenueLine>> byCurrency(List<EventRevenueLine> lines) {
        Map<String, List<EventRevenueLine>> out = new java.util.TreeMap<>(ReportCurrencies.order(cellCurrency));
        for (EventRevenueLine line : lines) {
            out.computeIfAbsent(currencyOf(line.currency()), k -> new ArrayList<>()).add(line);
        }
        return out;
    }

    /**
     * Generate one organizer's invoices for a period: one per currency its lines
     * are in, the cell's first (TIC-180). Each currency is generated on its own,
     * so one failing never stops the other.
     */
    public List<EventInvoice> generateOne(UUID organizerUuid, LocalDate periodStart, LocalDate periodEnd,
                                          List<EventRevenueLine> lines) {
        List<EventInvoice> out = new ArrayList<>();
        byCurrency(lines).forEach((cur, ofCurrency) ->
                generateOne(organizerUuid, periodStart, periodEnd, cur, ofCurrency).ifPresent(out::add));
        return out;
    }

    /**
     * Generate one organizer's invoice in one currency with metrics + error
     * isolation. Used by both the admin path and the scheduler. A unique-key
     * race (concurrent generator) and any unexpected error are swallowed to a
     * skip so a batch never aborts.
     */
    public Optional<EventInvoice> generateOne(UUID organizerUuid, LocalDate periodStart, LocalDate periodEnd,
                                              String currency, List<EventRevenueLine> lines) {
        try {
            Optional<EventInvoice> invoice = generator.generate(organizerUuid, periodStart, periodEnd, currency,
                    lines);
            if (invoice.isPresent()) {
                metrics.incGenerated(invoice.get().getTotalAmount(), invoice.get().getCurrency());
                // Email the organizer their invoice — best-effort, never fails the generation.
                invoiceNotifier.notifyIssued(invoice.get());
            } else {
                metrics.incGenerationSkipped();
            }
            return invoice;
        } catch (DataIntegrityViolationException race) {
            log.info("Invoice already exists organizer={} {}..{} {} (lost generation race) — skipping",
                    organizerUuid, periodStart, periodEnd, currency);
            metrics.incGenerationSkipped();
            return Optional.empty();
        } catch (RuntimeException ex) {
            log.error("Failed generating invoice organizer={} {}..{} {}", organizerUuid, periodStart, periodEnd,
                    currency, ex);
            metrics.incSchedulerError();
            return Optional.empty();
        }
    }

    /**
     * The scheduler's step for one organizer and one billing period: invoice
     * the days of the period that none of the organizer's invoices already
     * covers, and never a day twice.
     *
     * <p>The exact (organizer, period) key is not enough on its own once the
     * scheduler looks back over several periods. An organizer moved from
     * MONTHLY to WEEKLY has October on a monthly invoice, and the weekly pass
     * still holds the week of 26 Oct to 1 Nov: a different key, the same
     * events. Moved the other way, November's monthly invoice would repeat the
     * weekly ones for 1 to 8 Nov. So the days up to the latest invoice that
     * overlaps the period count as billed (whatever its status, as with the
     * unique key), and only the rest is invoiced, as a shorter period, from the
     * events that ended in it. That needs one more call to event-service, made
     * only for an organizer whose period is partly covered; when it cannot be
     * answered the organizer is skipped and the scheduler tries again on its
     * next run.
     *
     * <p>Only the LATEST overlapping invoice is read, so uninvoiced days before
     * it inside the period count as billed too (an invoice for 9 to 15 Nov and
     * none for 1 to 8 Nov leaves November invoiced from the 16th). Under-billing
     * an unusual history is the safe side; the other side is charging an
     * organizer twice.
     *
     * <p>{@code lines} are the organizer's lines for the whole period, from the
     * scheduler's one aggregation of it.
     *
     * <p><b>Per currency (TIC-180):</b> each currency the lines are in is
     * invoiced on its own invoice, and only that currency's invoices count as
     * covering its days. Returns every invoice generated, the cell
     * currency's first.
     */
    public List<EventInvoice> generateScheduled(UUID organizerUuid, BillingPeriod period,
                                                List<EventRevenueLine> lines) {
        List<EventInvoice> out = new ArrayList<>();
        byCurrency(lines).forEach((cur, ofCurrency) ->
                generateScheduled(organizerUuid, period, cur, ofCurrency).ifPresent(out::add));
        return out;
    }

    private Optional<EventInvoice> generateScheduled(UUID organizerUuid, BillingPeriod period, String currency,
                                                     List<EventRevenueLine> lines) {
        LocalDate periodStart = period.start();
        LocalDate periodEnd = period.endInclusive();
        Optional<LocalDate> coveredThrough =
                invoices.findLatestOverlappingPeriodEnd(organizerUuid, periodStart, periodEnd, currency);
        if (coveredThrough.isEmpty()) {
            return generateOne(organizerUuid, periodStart, periodEnd, currency, lines);
        }
        if (!coveredThrough.get().isBefore(periodEnd)) {
            log.debug("Organizer={} already invoiced in {} through {}: {}..{} skipped",
                    organizerUuid, currency, coveredThrough.get(), periodStart, periodEnd);
            metrics.incGenerationSkipped();
            return Optional.empty();
        }
        LocalDate from = coveredThrough.get().plusDays(1);
        Optional<Map<UUID, List<EventRevenueLine>>> rest = aggregateLinesForEndedEvents(organizerUuid, from, periodEnd);
        if (rest.isEmpty()) {
            log.warn("Organizer={} already invoiced through {}; could not resolve the events that ended in {}..{}, "
                    + "skipped until the next run", organizerUuid, coveredThrough.get(), from, periodEnd);
            return Optional.empty();
        }
        log.info("Organizer={} already invoiced in {} through {}: invoicing {}..{} only",
                organizerUuid, currency, coveredThrough.get(), from, periodEnd);
        List<EventRevenueLine> remaining = rest.get().getOrDefault(organizerUuid, List.of()).stream()
                .filter(line -> currencyOf(line.currency()).equals(currency))
                .toList();
        return generateOne(organizerUuid, from, periodEnd, currency, remaining);
    }

    // ------------------------------------------------------------------
    // Reads
    // ------------------------------------------------------------------

    /**
     * List invoices. {@code organizerScope} null = admin (all organizers, optionally
     * narrowed by {@code organizerFilter}); non-null = that organizer's own only.
     */
    @Transactional(readOnly = true)
    public PageResponse<InvoiceResponse> list(UUID organizerScope, UUID organizerFilter,
                                              InvoiceStatus status, Pageable pageable) {
        UUID effectiveOrganizer = organizerScope != null ? organizerScope : organizerFilter;
        return PageResponse.of(invoices.search(effectiveOrganizer, status, pageable),
                inv -> toResponse(inv, false));
    }

    /**
     * Fetch one invoice with its line items. {@code organizerScope} non-null limits
     * to that organizer's own — a miss (absent OR owned by someone else) is a 404,
     * so existence of another organizer's invoice never leaks.
     */
    @Transactional(readOnly = true)
    public InvoiceResponse getById(UUID id, UUID organizerScope) {
        EventInvoice invoice = (organizerScope == null
                ? invoices.findById(id)
                : invoices.findByIdAndOrganizerUuid(id, organizerScope))
                .orElseThrow(() -> new NotFoundException("Invoice " + id + " not found"));
        return toResponse(invoice, true);
    }

    /**
     * The dashboard totals. Top-level figures are the cell currency's (USD)
     * invoices; {@code currencies} lists every currency invoiced, the cell's
     * first (TIC-180): money billed in ZWG is never added to USD.
     */
    @Transactional(readOnly = true)
    public InvoiceSummaryResponse summary() {
        final class Totals {
            long total;
            BigDecimal totalBilled = BigDecimal.ZERO;
            long issued;
            long overdue;
            long paid;
            long cancelled;
            BigDecimal outstanding = BigDecimal.ZERO;
            BigDecimal paidAmount = BigDecimal.ZERO;
        }
        Map<String, Totals> byCurrency = new java.util.TreeMap<>(ReportCurrencies.order(cellCurrency));
        for (InvoiceStatusAggregate row : invoices.summariseByStatus()) {
            Totals t = byCurrency.computeIfAbsent(currencyOf(row.getCurrency()), k -> new Totals());
            long count = row.getCount();
            BigDecimal amount = row.getTotal() == null ? BigDecimal.ZERO : row.getTotal();
            t.total += count;
            t.totalBilled = t.totalBilled.add(amount);
            switch (row.getStatus()) {
                case ISSUED -> {
                    t.issued += count;
                    t.outstanding = t.outstanding.add(amount);
                }
                case OVERDUE -> {
                    t.overdue += count;
                    t.outstanding = t.outstanding.add(amount);
                }
                case PAID -> {
                    t.paid += count;
                    t.paidAmount = t.paidAmount.add(amount);
                }
                case CANCELLED -> t.cancelled += count;
            }
        }
        List<InvoiceSummaryResponse.CurrencySummary> currencies = new ArrayList<>(byCurrency.size());
        byCurrency.forEach((cur, t) -> currencies.add(new InvoiceSummaryResponse.CurrencySummary(cur, t.total,
                InvoiceCalculations.scale2(t.totalBilled), t.issued, t.overdue, t.paid, t.cancelled,
                InvoiceCalculations.scale2(t.outstanding), InvoiceCalculations.scale2(t.paidAmount))));
        Totals cell = byCurrency.getOrDefault(cellCurrency, new Totals());
        return new InvoiceSummaryResponse(cell.total, InvoiceCalculations.scale2(cell.totalBilled),
                cell.issued, cell.overdue, cell.paid, cell.cancelled,
                InvoiceCalculations.scale2(cell.outstanding), InvoiceCalculations.scale2(cell.paidAmount),
                cellCurrency, currencies);
    }

    // ------------------------------------------------------------------
    // Lifecycle transitions
    // ------------------------------------------------------------------

    @Transactional
    public InvoiceResponse markPaid(UUID id) {
        EventInvoice invoice = load(id);
        if (invoice.getStatus() == InvoiceStatus.PAID) {
            return toResponse(invoice, true); // idempotent
        }
        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            throw new BookingConflictException("Cannot mark a cancelled invoice as paid.");
        }
        invoice.setStatus(InvoiceStatus.PAID);
        invoice.setPaidAt(LocalDateTime.now(ZoneOffset.UTC));
        metrics.incPaid();
        log.info("Invoice {} marked PAID", invoice.getInvoiceNumber());
        return toResponse(invoices.save(invoice), true);
    }

    @Transactional
    public InvoiceResponse cancel(UUID id) {
        EventInvoice invoice = load(id);
        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            return toResponse(invoice, true); // idempotent
        }
        if (invoice.getStatus() == InvoiceStatus.PAID) {
            throw new BookingConflictException("Cannot cancel a paid invoice.");
        }
        invoice.setStatus(InvoiceStatus.CANCELLED);
        invoice.setCancelledAt(LocalDateTime.now(ZoneOffset.UTC));
        metrics.incCancelled();
        log.info("Invoice {} CANCELLED", invoice.getInvoiceNumber());
        return toResponse(invoices.save(invoice), true);
    }

    /**
     * Flip every unpaid, past-due ISSUED invoice to OVERDUE. Returns the
     * flipped invoices so the scheduler can email each organizer their
     * overdue notice AFTER this transaction commits (a notification failure
     * must never roll back the status flip).
     */
    @Transactional
    public List<EventInvoice> flagOverdue(LocalDateTime asOf) {
        List<EventInvoice> due = invoices.findIssuedPastDue(asOf);
        if (due.isEmpty()) {
            return List.of();
        }
        for (EventInvoice invoice : due) {
            invoice.setStatus(InvoiceStatus.OVERDUE);
        }
        invoices.saveAll(due);
        metrics.incOverdueFlagged(due.size());
        log.info("Flagged {} invoice(s) OVERDUE", due.size());
        return due;
    }

    /**
     * Claims the ISSUED invoices due within {@code [asOf, asOf+leadTime)} that
     * haven't had their due-soon reminder yet: stamps {@code dueSoonNotifiedAt}
     * and returns them for the scheduler to email AFTER this commits. Stamping
     * on the claim (not on delivery success) means a failed email is a log
     * line, never daily retry spam — same discipline as the booking reminders.
     */
    @Transactional
    public List<EventInvoice> claimDueSoon(LocalDateTime asOf, Duration leadTime) {
        List<EventInvoice> dueSoon = invoices.findIssuedDueSoonUnnotified(asOf, asOf.plus(leadTime));
        if (dueSoon.isEmpty()) {
            return List.of();
        }
        for (EventInvoice invoice : dueSoon) {
            invoice.setDueSoonNotifiedAt(asOf);
        }
        invoices.saveAll(dueSoon);
        log.info("Claimed {} invoice(s) for due-soon reminders", dueSoon.size());
        return dueSoon;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private EventInvoice load(UUID id) {
        return invoices.findById(id).orElseThrow(() -> new NotFoundException("Invoice " + id + " not found"));
    }

    private void validatePeriod(LocalDate periodStart, LocalDate periodEnd) {
        if (periodStart == null || periodEnd == null) {
            throw new BadRequestException("periodStart and periodEnd are required.");
        }
        if (periodStart.isAfter(periodEnd)) {
            throw new BadRequestException(
                    "periodStart (" + periodStart + ") must not be after periodEnd (" + periodEnd + ").");
        }
        if (ChronoUnit.DAYS.between(periodStart, periodEnd) > MAX_PERIOD_DAYS) {
            throw new BadRequestException("Billing period must not exceed " + MAX_PERIOD_DAYS + " days.");
        }
    }

    private static String key(UUID organizerUuid, UUID eventId, String currency) {
        return organizerUuid + "|" + eventId + "|" + currency;
    }

    /**
     * Map an invoice to its API shape. {@code includeLineItems=false} skips touching
     * the lazy {@code lineItems} collection — used by the list endpoint to avoid an
     * N+1 across the page.
     */
    private static InvoiceResponse toResponse(EventInvoice i, boolean includeLineItems) {
        List<InvoiceLineItemResponse> lines = includeLineItems
                ? i.getLineItems().stream()
                .map(li -> new InvoiceLineItemResponse(li.getEventId(), li.getConfirmedBookings(),
                        li.getTicketsSold(), li.getGrossSales(), li.getCommissionAmount()))
                .toList()
                : null;
        return new InvoiceResponse(
                i.getId(), i.getInvoiceNumber(), i.getOrganizerUuid(),
                i.getPeriodStart(), i.getPeriodEnd(), i.getStatus().name(), i.getCurrency(),
                i.getConfirmedBookings(), i.getTicketsSold(), i.getGrossSales(),
                i.getCommissionRate(), i.getCommissionAmount(), i.getTaxRate(), i.getTaxAmount(), i.getTotalAmount(),
                i.getIssuedAt(), i.getDueAt(), i.getPaidAt(), i.getCancelledAt(), lines);
    }
}
