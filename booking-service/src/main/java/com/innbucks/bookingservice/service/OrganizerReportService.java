package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.dto.report.BucketSize;
import com.innbucks.bookingservice.dto.report.ReportMetaDTO;
import com.innbucks.bookingservice.dto.report.CategoryRevenueDTO;
import com.innbucks.bookingservice.dto.report.PaymentMethodRevenueDTO;
import com.innbucks.bookingservice.dto.report.PriceTierRevenueDTO;
import com.innbucks.bookingservice.dto.report.EventRevenueDTO;
import com.innbucks.bookingservice.dto.report.RevenueSummaryDTO;
import com.innbucks.bookingservice.dto.report.SalesBucketDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.exception.BadRequestException;
import com.innbucks.bookingservice.util.MsisdnMasking;
import com.innbucks.bookingservice.util.PaymentMethods;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.innbucks.bookingservice.repository.OrganizerReportRepository;

/**
 * Financial reports for an EVENT_ORGANIZER, scoped to the events they own
 * (Booking.tenantUserUuid == the caller's organizerUuid). Revenue is taken
 * from CONFIRMED bookings (a booking confirms only after payment), with admin
 * reversals (CANCELLED + availabilityReleased) reported as refunds.
 *
 * <p>Aggregation is done in-memory from period-bounded, organizer-scoped
 * fetches — see {@link OrganizerReportRepository} for why money isn't SUMmed
 * over an item join. An organizer's per-period booking volume is bounded
 * (capacity-limited events), so the fetch is modest and the code stays simple
 * and unit-testable.
 */
@Service
@Slf4j
public class OrganizerReportService {

    /** Hard cap on the look-back window to keep an unbounded export honest. */
    private static final int DEFAULT_WINDOW_DAYS = 30;

    private final OrganizerReportRepository repository;
    private final String currency;

    public OrganizerReportService(OrganizerReportRepository repository,
                                  @Value("${innbucks.currency:USD}") String currency) {
        this.repository = repository;
        this.currency = (currency == null || currency.isBlank()) ? "USD" : currency;
    }

    @Transactional(readOnly = true)
    public RevenueSummaryDTO revenueSummary(UUID organizerUuid, UUID eventId, LocalDate from, LocalDate to) {
        return revenueSummary(organizerUuid, ReportEvents.event(eventId), from, to);
    }

    @Transactional(readOnly = true)
    public RevenueSummaryDTO revenueSummary(UUID organizerUuid, ReportEvents events, LocalDate from, LocalDate to) {
        UUID eventId = events.eventId();
        Range r = resolveRange(from, to);
        List<Booking> confirmed = confirmed(organizerUuid, events, r);
        List<Booking> reversed = events.keep(
                repository.findReversed(organizerUuid, events.queryEventId(), r.start(), r.end()));

        long confirmedBookings = confirmed.size();
        long ticketsSold = 0;
        BigDecimal confirmedTotal = BigDecimal.ZERO;
        BigDecimal cash = BigDecimal.ZERO;
        BigDecimal points = BigDecimal.ZERO;
        for (Booking b : confirmed) {
            ticketsSold += ticketCount(b);
            confirmedTotal = confirmedTotal.add(nz(b.getTotalAmount()));
            cash = cash.add(nz(b.getCashAmount()));
            points = points.add(nz(b.getPointsUsed()));
        }
        BigDecimal refundedTotal = BigDecimal.ZERO;
        for (Booking b : reversed) {
            refundedTotal = refundedTotal.add(nz(b.getTotalAmount()));
        }
        BigDecimal gross = confirmedTotal.add(refundedTotal);
        BigDecimal net = confirmedTotal;
        BigDecimal aov = confirmedBookings == 0 ? BigDecimal.ZERO
                : net.divide(BigDecimal.valueOf(confirmedBookings), 2, RoundingMode.HALF_UP);

        return new RevenueSummaryDTO(
                r.from(), r.to(), eventId,
                confirmedBookings, ticketsSold,
                scale2(gross), scale2(cash), scale2(points),
                reversed.size(), scale2(refundedTotal),
                scale2(net), aov, currency,
                byPaymentMethod(confirmed));
    }

    /**
     * Confirmed bookings grouped by the method that paid them, largest amount
     * first (then by code, so the order is stable). Summed from the same rows
     * as netRevenue, so the split always adds up to it.
     */
    private static List<PaymentMethodRevenueDTO> byPaymentMethod(List<Booking> confirmed) {
        Map<String, MethodTotals> byMethod = new LinkedHashMap<>();
        for (Booking b : confirmed) {
            String rail = b.getPaymentRail();
            String code = rail == null ? PaymentMethodRevenueDTO.NOT_RECORDED : PaymentMethods.code(rail);
            String label = rail == null ? PaymentMethodRevenueDTO.NOT_RECORDED_LABEL : PaymentMethods.label(rail);
            MethodTotals t = byMethod.computeIfAbsent(code, c -> new MethodTotals(label));
            t.bookings++;
            t.tickets += ticketCount(b);
            t.amount = t.amount.add(nz(b.getTotalAmount()));
        }
        return byMethod.entrySet().stream()
                .map(e -> new PaymentMethodRevenueDTO(e.getKey(), e.getValue().label,
                        e.getValue().bookings, e.getValue().tickets, scale2(e.getValue().amount)))
                .sorted(Comparator.comparing(PaymentMethodRevenueDTO::amount).reversed()
                        .thenComparing(PaymentMethodRevenueDTO::method))
                .toList();
    }

    private static final class MethodTotals {
        private final String label;
        private long bookings;
        private long tickets;
        private BigDecimal amount = BigDecimal.ZERO;

        private MethodTotals(String label) {
            this.label = label;
        }
    }

    @Transactional(readOnly = true)
    public List<EventRevenueDTO> revenueByEvent(UUID organizerUuid, LocalDate from, LocalDate to) {
        return revenueByEvent(organizerUuid, ReportEvents.all(), from, to);
    }

    /** One row per event; for a series, one row per date that sold or refunded in the window. */
    @Transactional(readOnly = true)
    public List<EventRevenueDTO> revenueByEvent(UUID organizerUuid, ReportEvents events, LocalDate from, LocalDate to) {
        Range r = resolveRange(from, to);
        List<Booking> confirmed = confirmed(organizerUuid, events, r);
        List<Booking> reversed = events.keep(
                repository.findReversed(organizerUuid, events.queryEventId(), r.start(), r.end()));

        Map<UUID, long[]> counts = new LinkedHashMap<>();      // eventId -> [bookings, tickets]
        Map<UUID, BigDecimal> confirmedTotals = new LinkedHashMap<>();
        Map<UUID, BigDecimal> refundTotals = new LinkedHashMap<>();
        for (Booking b : confirmed) {
            UUID ev = b.getEventId();
            long[] c = counts.computeIfAbsent(ev, k -> new long[2]);
            c[0]++;
            c[1] += ticketCount(b);
            confirmedTotals.merge(ev, nz(b.getTotalAmount()), BigDecimal::add);
        }
        for (Booking b : reversed) {
            refundTotals.merge(b.getEventId(), nz(b.getTotalAmount()), BigDecimal::add);
        }

        // Union of events that had a confirmed sale OR a refund in the window.
        List<UUID> eventIds = new ArrayList<>(counts.keySet());
        for (UUID ev : refundTotals.keySet()) {
            if (!counts.containsKey(ev)) eventIds.add(ev);
        }

        List<EventRevenueDTO> out = new ArrayList<>();
        for (UUID ev : eventIds) {
            long[] c = counts.getOrDefault(ev, new long[2]);
            BigDecimal confirmedTotal = confirmedTotals.getOrDefault(ev, BigDecimal.ZERO);
            BigDecimal refunded = refundTotals.getOrDefault(ev, BigDecimal.ZERO);
            out.add(new EventRevenueDTO(ev, c[0], c[1],
                    scale2(confirmedTotal.add(refunded)), scale2(refunded), scale2(confirmedTotal)));
        }
        out.sort(Comparator.comparing(EventRevenueDTO::netRevenue).reversed());
        return out;
    }

    @Transactional(readOnly = true)
    public List<CategoryRevenueDTO> revenueByCategory(UUID organizerUuid, UUID eventId, LocalDate from, LocalDate to) {
        return revenueByCategory(organizerUuid, ReportEvents.event(eventId), from, to);
    }

    /**
     * Revenue per ticket category and price tier. For one event, keyed by the
     * category's and tier's ids. For a series (TIC-72), keyed by NAME: each
     * date has its own category and tier ids, copied from the template by
     * name, so "VIP" on every date is one row, with no {@code categoryId} and
     * no {@code priceTierId}.
     */
    @Transactional(readOnly = true)
    public List<CategoryRevenueDTO> revenueByCategory(UUID organizerUuid, ReportEvents events,
                                                      LocalDate from, LocalDate to) {
        if (events.eventId() == null && !events.isSeries()) {
            throw new BadRequestException("eventId or seriesId is required for the per-category breakdown.");
        }
        Range r = resolveRange(from, to);
        List<Booking> confirmed = confirmed(organizerUuid, events, r);
        boolean byName = events.isSeries();

        Map<Object, CategoryAccumulator> byCategory = new LinkedHashMap<>();
        for (Booking b : confirmed) {
            if (b.getItems() == null) continue;
            for (BookingItem item : b.getItems()) {
                Object categoryKey = byName ? String.valueOf(item.getCategoryName()) : item.getCategoryId();
                CategoryAccumulator acc = byCategory.computeIfAbsent(categoryKey,
                        k -> new CategoryAccumulator(byName ? null : item.getCategoryId(), item.getCategoryName()));
                acc.tickets++;
                acc.revenue = acc.revenue.add(nz(item.getPriceAtBooking()));
                // Bookings come oldest first, so tiers are listed in the order
                // they first sold, which is the order they ran. The full price
                // is the null key either way.
                Object tierKey = item.getPriceTierId() == null ? null
                        : byName ? String.valueOf(item.getPriceTierName()) : item.getPriceTierId();
                TierAccumulator tier = acc.tiers.computeIfAbsent(tierKey,
                        k -> new TierAccumulator(byName ? null : item.getPriceTierId(),
                                item.getPriceTierId() == null ? PriceTierRevenueDTO.FULL_PRICE : item.getPriceTierName()));
                tier.tickets++;
                tier.revenue = tier.revenue.add(nz(item.getPriceAtBooking()));
            }
        }
        List<CategoryRevenueDTO> out = new ArrayList<>();
        byCategory.forEach((categoryKey, acc) -> {
            List<PriceTierRevenueDTO> tiers = new ArrayList<>();
            acc.tiers.forEach((tierKey, tier) -> {
                if (tierKey != null) {
                    tiers.add(new PriceTierRevenueDTO(tier.id, tier.name, tier.tickets, scale2(tier.revenue)));
                }
            });
            TierAccumulator full = acc.tiers.get(null);
            if (full != null) {
                tiers.add(new PriceTierRevenueDTO(null, full.name, full.tickets, scale2(full.revenue)));
            }
            out.add(new CategoryRevenueDTO(acc.id, acc.name, acc.tickets, scale2(acc.revenue), tiers));
        });
        out.sort(Comparator.comparing(CategoryRevenueDTO::revenue).reversed());
        return out;
    }

    @Transactional(readOnly = true)
    public List<SalesBucketDTO> salesTimeSeries(UUID organizerUuid, UUID eventId,
                                                LocalDate from, LocalDate to, BucketSize bucket) {
        return salesTimeSeries(organizerUuid, ReportEvents.event(eventId), from, to, bucket);
    }

    @Transactional(readOnly = true)
    public List<SalesBucketDTO> salesTimeSeries(UUID organizerUuid, ReportEvents events,
                                                LocalDate from, LocalDate to, BucketSize bucket) {
        Range r = resolveRange(from, to);
        BucketSize size = bucket == null ? BucketSize.DAY : bucket;
        List<Booking> confirmed = confirmed(organizerUuid, events, r);

        // Sorted map keyed by bucket start so the series comes out chronological.
        Map<LocalDate, long[]> counts = new java.util.TreeMap<>();   // [bookings, tickets]
        Map<LocalDate, BigDecimal> totals = new java.util.HashMap<>();
        for (Booking b : confirmed) {
            LocalDate key = bucketStart(b.getCreatedAt().toLocalDate(), size);
            long[] c = counts.computeIfAbsent(key, k -> new long[2]);
            c[0]++;
            c[1] += ticketCount(b);
            totals.merge(key, nz(b.getTotalAmount()), BigDecimal::add);
        }
        List<SalesBucketDTO> out = new ArrayList<>();
        counts.forEach((key, c) ->
                out.add(new SalesBucketDTO(key, c[0], c[1], scale2(totals.getOrDefault(key, BigDecimal.ZERO)))));
        return out;
    }

    /** CSV ledger of the period's CONFIRMED bookings, ordered by createdAt. */
    @Transactional(readOnly = true)
    public String confirmedBookingsCsv(UUID organizerUuid, UUID eventId, LocalDate from, LocalDate to) {
        return confirmedBookingsCsv(organizerUuid, ReportEvents.event(eventId), from, to);
    }

    @Transactional(readOnly = true)
    public String confirmedBookingsCsv(UUID organizerUuid, ReportEvents events, LocalDate from, LocalDate to) {
        Range r = resolveRange(from, to);
        List<Booking> confirmed = confirmed(organizerUuid, events, r);

        // V22 appends customerName + attendees (named guests on the booking's
        // tickets, "; "-joined, names only). Still one row per BOOKING — this
        // is the accountant's ledger, not the guest list; the per-ticket guest
        // list with contacts is GET /bookings/by-event/{id}. V27 appends
        // promoCode + discountAmount at the END, so a positional parser of the
        // old export keeps working; totalAmount is already after the discount.
        // V29 appends paymentMethod (in words, empty when not recorded) after them.
        // TIC-43 appends seats: each seated ticket's place and gates.
        // TIC-75 appends fares last: e.g. "2 x Child; 1 x Infant on a lap".
        StringBuilder sb = new StringBuilder();
        sb.append("confirmationNumber,eventId,createdAt,ticketsSold,totalAmount,cashAmount,pointsUsed,phone,customerName,attendees,promoCode,discountAmount,paymentMethod,assignedNumbers,seats,fares\n");
        for (Booking b : confirmed) {
            sb.append(csv(b.getConfirmationNumber())).append(',')
              .append(csv(b.getEventId())).append(',')
              .append(b.getCreatedAt() == null ? "" : b.getCreatedAt().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append(',')
              .append(ticketCount(b)).append(',')
              .append(scale2(nz(b.getTotalAmount()))).append(',')
              .append(scale2(nz(b.getCashAmount()))).append(',')
              .append(scale2(nz(b.getPointsUsed()))).append(',')
              .append(csv(MsisdnMasking.mask(b.getPhoneNumber()))).append(',')
              .append(csv(b.getCustomerName())).append(',')
              .append(csv(attendeeNames(b))).append(',')
              .append(csv(b.getPromoCode())).append(',')
              .append(b.getDiscountAmount() == null ? "" : scale2(b.getDiscountAmount())).append(',')
              .append(csv(PaymentMethods.label(b.getPaymentRail()))).append(',')
              .append(csv(assignedNumbers(b))).append(',')
              .append(csv(seats(b))).append(',')
              .append(csv(fares(b))).append('\n');
        }
        return sb.toString();
    }

    /** The booking's assigned numbers (V34), "; "-joined in ticket order; empty when none. */
    private static String assignedNumbers(Booking b) {
        if (b.getItems() == null) return "";
        return b.getItems().stream()
                .sorted(java.util.Comparator.comparing((BookingItem i) -> i.getSeatNumber() == null
                        ? Integer.MAX_VALUE : i.getSeatNumber()))
                .map(BookingItem::getAssignedNumber)
                .filter(n -> n != null && !n.isBlank())
                .collect(Collectors.joining("; "));
    }

    /**
     * The booking's seated tickets (TIC-43), "; "-joined in ticket order, e.g.
     * "Section N1, Row A, Seat 12 (Gate 3)"; empty on a booking with no seating plan.
     */
    private static String seats(Booking b) {
        if (b.getItems() == null) return "";
        return b.getItems().stream()
                .filter(BookingItem::isSeated)
                .sorted(java.util.Comparator.comparing((BookingItem i) -> i.getSeatNumber() == null
                        ? Integer.MAX_VALUE : i.getSeatNumber()))
                .map(i -> i.placeText() + (i.gateText() == null ? "" : " (" + i.gateText() + ")"))
                .collect(Collectors.joining("; "));
    }

    /**
     * The booking's tickets bought at a fare (TIC-75), counted by fare name in
     * the order first bought, e.g. "2 x Child; 1 x Infant on a lap"; empty when
     * every ticket is at the standard fare.
     */
    private static String fares(Booking b) {
        if (b.getItems() == null) return "";
        java.util.Map<String, Long> byFare = b.getItems().stream()
                .sorted(java.util.Comparator.comparing((BookingItem i) -> i.getSeatNumber() == null
                        ? Integer.MAX_VALUE : i.getSeatNumber()))
                .map(BookingItem::getFareName)
                .filter(n -> n != null && !n.isBlank())
                .collect(Collectors.groupingBy(n -> n, java.util.LinkedHashMap::new, Collectors.counting()));
        return byFare.entrySet().stream().map(e -> e.getValue() + " x " + e.getKey())
                .collect(Collectors.joining("; "));
    }

    /** Named attendees across the booking's tickets, "; "-joined; empty when none. */
    private static String attendeeNames(Booking b) {
        if (b.getItems() == null) return "";
        return b.getItems().stream()
                .map(BookingItem::getAttendeeName)
                .filter(n -> n != null && !n.isBlank())
                .map(String::trim)
                .collect(Collectors.joining("; "));
    }

    /**
     * The window a report over {@code [from, to]} will actually cover, for
     * stamping provenance on the response.
     *
     * <p>Routed through the same {@link #resolveRange} the queries use rather
     * than re-deriving the defaults, so the period a client prints on an export
     * cannot drift from the rows in it. It also means an invalid range is
     * rejected identically whether or not the caller reads the meta.
     */
    public ReportMetaDTO resolvedMeta(UUID organizerUuid, UUID eventId, LocalDate from, LocalDate to) {
        return resolvedMeta(organizerUuid, ReportEvents.event(eventId), from, to);
    }

    public ReportMetaDTO resolvedMeta(UUID organizerUuid, ReportEvents events, LocalDate from, LocalDate to) {
        Range range = resolveRange(from, to);
        return ReportMetaDTO.of(range.from(), range.to(), events.eventId(), organizerUuid, events.seriesId());
    }

    /** Validate + default the [from, to] window into a half-open instant range. */
    private Range resolveRange(LocalDate from, LocalDate to) {
        LocalDate resolvedTo = to != null ? to : LocalDate.now(ZoneOffset.UTC);
        LocalDate resolvedFrom = from != null ? from : resolvedTo.minusDays(DEFAULT_WINDOW_DAYS - 1L);
        if (resolvedFrom.isAfter(resolvedTo)) {
            throw new BadRequestException("'from' (" + resolvedFrom + ") must not be after 'to' (" + resolvedTo + ").");
        }
        // Half-open [start, end): start at 00:00 of `from`, end at 00:00 of the
        // day AFTER `to`, so the whole `to` day is included.
        return new Range(resolvedFrom, resolvedTo,
                resolvedFrom.atStartOfDay(), resolvedTo.plusDays(1).atStartOfDay());
    }

    private static LocalDate bucketStart(LocalDate day, BucketSize size) {
        return size == BucketSize.WEEK
                ? day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                : day;
    }

    private static int ticketCount(Booking b) {
        return b.getItems() == null ? 0 : b.getItems().size();
    }

    /**
     * Add-on sales on CONFIRMED bookings in the window (V33), one row per
     * add-on and event, highest revenue first. Reversed bookings are CANCELLED,
     * so they are not counted. Ticket prices are the per-category report's;
     * together they make up the revenue summary's net.
     */
    /**
     * The box office cash-up (V35): per account, the cash taken by its sales
     * and handed back by its voids in the window, and every entry behind it.
     * A sale counts on the day it was made, a void on the day it was made, so
     * a sale voided the next day is in both days' cash-ups, each on its side.
     *
     * <p>A sales agent's cash sale (V36) is on the agent's own till, under the
     * name the organizer gave them (an agent may have no email), and so is its
     * void: the organizer presses void, but the cash comes back out of what
     * the agent took, the same way the sales-agent reports count it. Two
     * agents with the same name are still two tills. An organizer account's
     * sales and voids are attributed by account name as before.
     */
    @Transactional(readOnly = true)
    public com.innbucks.bookingservice.dto.report.CashUpReportDTO cashUp(
            UUID organizerUuid, UUID eventId, LocalDate from, LocalDate to) {
        return cashUp(organizerUuid, ReportEvents.event(eventId), from, to);
    }

    @Transactional(readOnly = true)
    public com.innbucks.bookingservice.dto.report.CashUpReportDTO cashUp(
            UUID organizerUuid, ReportEvents events, LocalDate from, LocalDate to) {
        Range r = resolveRange(from, to);
        final class Till {
            int sales;
            int tickets;
            BigDecimal taken = BigDecimal.ZERO;
            int voids;
            BigDecimal returned = BigDecimal.ZERO;
        }
        // A till is an account's name, or an agent's row (with the agent's name).
        record TillKey(String name, UUID agentId) { }
        Map<TillKey, Till> tills = new java.util.TreeMap<>(
                Comparator.comparing(TillKey::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(TillKey::agentId, Comparator.nullsFirst(Comparator.naturalOrder())));
        List<com.innbucks.bookingservice.dto.report.CashUpReportDTO.Entry> entries = new ArrayList<>();
        for (Booking b : events.keep(
                repository.findCashSalesWithItems(organizerUuid, events.queryEventId(), r.start(), r.end()))) {
            int tickets = b.getItems() == null ? 0 : b.getItems().size();
            BigDecimal amount = scale2(nz(b.getTotalAmount()));
            boolean agentSale = b.getSoldByAgentId() != null;
            if (within(b.getCreatedAt(), r)) {
                TillKey key = new TillKey(nameOr(b.getSoldByName()), b.getSoldByAgentId());
                Till t = tills.computeIfAbsent(key, k -> new Till());
                t.sales++;
                t.tickets += tickets;
                t.taken = t.taken.add(amount);
                entries.add(new com.innbucks.bookingservice.dto.report.CashUpReportDTO.Entry("SALE", b.getCreatedAt(),
                        key.name(), b.getId(), b.getConfirmationNumber(), b.getEventId(),
                        b.getCustomerName(), tickets, amount, null));
            }
            if (b.getCancelReason() == Booking.CancelReason.CASH_VOIDED && within(b.getVoidedAt(), r)) {
                TillKey key = agentSale
                        ? new TillKey(nameOr(b.getSoldByName()), b.getSoldByAgentId())
                        : new TillKey(nameOr(b.getVoidedByName()), null);
                Till t = tills.computeIfAbsent(key, k -> new Till());
                t.voids++;
                t.returned = t.returned.add(amount);
                entries.add(new com.innbucks.bookingservice.dto.report.CashUpReportDTO.Entry("VOID", b.getVoidedAt(),
                        key.name(), b.getId(), b.getConfirmationNumber(), b.getEventId(),
                        b.getCustomerName(), tickets, amount, b.getVoidReason()));
            }
        }
        entries.sort(Comparator.comparing(com.innbucks.bookingservice.dto.report.CashUpReportDTO.Entry::at));
        List<com.innbucks.bookingservice.dto.report.CashUpReportDTO.Seller> sellers = new ArrayList<>();
        int sales = 0, tickets = 0, voids = 0;
        BigDecimal taken = BigDecimal.ZERO, returned = BigDecimal.ZERO;
        for (Map.Entry<TillKey, Till> e : tills.entrySet()) {
            Till t = e.getValue();
            sellers.add(new com.innbucks.bookingservice.dto.report.CashUpReportDTO.Seller(e.getKey().name(), t.sales,
                    t.tickets, scale2(t.taken), t.voids, scale2(t.returned), scale2(t.taken.subtract(t.returned)),
                    e.getKey().agentId()));
            sales += t.sales;
            tickets += t.tickets;
            voids += t.voids;
            taken = taken.add(t.taken);
            returned = returned.add(t.returned);
        }
        return new com.innbucks.bookingservice.dto.report.CashUpReportDTO(sellers,
                new com.innbucks.bookingservice.dto.report.CashUpReportDTO.Totals(sales, tickets, scale2(taken), voids,
                        scale2(returned), scale2(taken.subtract(returned))),
                entries);
    }

    private static boolean within(LocalDateTime at, Range r) {
        return at != null && !at.isBefore(r.start()) && at.isBefore(r.end());
    }

    private static String nameOr(String name) {
        return name == null || name.isBlank() ? "Unknown" : name;
    }

    @Transactional(readOnly = true)
    public List<com.innbucks.bookingservice.dto.report.AddOnSalesDTO> addOnSales(
            UUID organizerUuid, UUID eventId, LocalDate from, LocalDate to) {
        return addOnSales(organizerUuid, ReportEvents.event(eventId), from, to);
    }

    /** One row per add-on and event: a series lists each date's add-ons on their own rows. */
    @Transactional(readOnly = true)
    public List<com.innbucks.bookingservice.dto.report.AddOnSalesDTO> addOnSales(
            UUID organizerUuid, ReportEvents events, LocalDate from, LocalDate to) {
        Range r = resolveRange(from, to);
        // Oldest first, so the last name seen for an add-on is the latest.
        List<Booking> confirmed = confirmed(organizerUuid, events, r);
        record Key(UUID addOnId, UUID eventId) { }
        final class Acc {
            String name;
            String categoryName;
            long sold;
            BigDecimal revenue = BigDecimal.ZERO;
        }
        Map<Key, Acc> byAddOn = new LinkedHashMap<>();
        for (Booking b : confirmed) {
            if (b.getItems() == null) continue;
            for (BookingItem item : b.getItems()) {
                if (item.getAddOns() == null) continue;
                for (com.innbucks.bookingservice.dto.BookingAddOnDTO a : item.getAddOns()) {
                    Acc acc = byAddOn.computeIfAbsent(new Key(a.getAddOnId(), b.getEventId()), k -> new Acc());
                    acc.name = a.getName();
                    acc.categoryName = item.getCategoryName();
                    acc.sold++;
                    acc.revenue = acc.revenue.add(nz(a.getPrice()));
                }
            }
        }
        List<com.innbucks.bookingservice.dto.report.AddOnSalesDTO> out = new ArrayList<>();
        byAddOn.forEach((k, acc) -> out.add(new com.innbucks.bookingservice.dto.report.AddOnSalesDTO(
                k.addOnId(), acc.name, k.eventId(), acc.categoryName, acc.sold, scale2(acc.revenue))));
        out.sort(Comparator.comparing(com.innbucks.bookingservice.dto.report.AddOnSalesDTO::revenue).reversed()
                .thenComparing(com.innbucks.bookingservice.dto.report.AddOnSalesDTO::name,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        return out;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static BigDecimal scale2(BigDecimal v) {
        return nz(v).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Minimal CSV cell escaping: neutralise spreadsheet formula injection (a
     * leading = + - @ / tab / CR is executed as a formula by Excel/Sheets), then
     * quote when the value contains a comma/quote/newline.
     */
    private static String csv(Object value) {
        if (value == null) return "";
        String s = String.valueOf(value);
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
            s = "'" + s;
        }
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return '"' + s.replace("\"", "\"\"") + '"';
        }
        return s;
    }

    private record Range(LocalDate from, LocalDate to, LocalDateTime start, LocalDateTime end) { }

    private static final class CategoryAccumulator {
        final UUID id;
        final String name;
        long tickets;
        BigDecimal revenue = BigDecimal.ZERO;
        /** By price tier id (a series: name), null for the full price, in the order each first sold. */
        final Map<Object, TierAccumulator> tiers = new LinkedHashMap<>();
        CategoryAccumulator(UUID id, String name) { this.id = id; this.name = name; }
    }

    private static final class TierAccumulator {
        final UUID id;
        final String name;
        long tickets;
        BigDecimal revenue = BigDecimal.ZERO;
        TierAccumulator(UUID id, String name) { this.id = id; this.name = name; }
    }

    /** The window's confirmed bookings for these events. */
    private List<Booking> confirmed(UUID organizerUuid, ReportEvents events, Range r) {
        return events.keep(repository.findConfirmedWithItems(organizerUuid, events.queryEventId(), r.start(), r.end()));
    }
}
