package com.innbucks.bookingservice.testsupport;

import com.innbucks.bookingservice.dto.BookingAddOnDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.repository.OrganizerReportRows;
import com.innbucks.bookingservice.repository.ReportScope;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * {@link OrganizerReportRows} over a list of bookings instead of Postgres: what
 * the reports' queries mean, in Java. Unit tests give a report the bookings it
 * is about, and {@code OrganizerReportRowsPostgresIT} holds the queries to it.
 */
public class ReportRowsInMemory extends OrganizerReportRows {

    /** Oldest first, as the reports read them. */
    private final List<Booking> bookings;

    public ReportRowsInMemory(Booking... bookings) {
        this(List.of(bookings));
    }

    public ReportRowsInMemory(List<Booking> bookings) {
        super(null, null);
        this.bookings = bookings.stream()
                .sorted(Comparator.comparing(Booking::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    @Override
    public List<Sales> sales(ReportScope scope, SalesBy by) {
        record Key(String currency, Object split) { }
        return group(confirmed(scope), b -> new Key(b.getCurrency(), switch (by) {
            case PAYMENT_RAIL -> b.getPaymentRail();
            case EVENT -> b.getEventId();
            case DAY -> b.getCreatedAt().toLocalDate();
        })).entrySet().stream().map(e -> new Sales(e.getKey().currency(),
                by == SalesBy.PAYMENT_RAIL ? (String) e.getKey().split() : null,
                by == SalesBy.EVENT ? (UUID) e.getKey().split() : null,
                by == SalesBy.DAY ? (LocalDate) e.getKey().split() : null,
                e.getValue().size(), tickets(e.getValue()), sum(e.getValue(), Booking::getTotalAmount),
                sum(e.getValue(), Booking::getCashAmount), sum(e.getValue(), Booking::getPointsUsed))).toList();
    }

    @Override
    public List<Refunds> refunds(ReportScope scope) {
        record Key(String currency, UUID eventId) { }
        return group(owned(scope).filter(b -> made(b, scope))
                .filter(b -> b.getStatus() == Booking.BookingStatus.CANCELLED && b.isAvailabilityReleased()),
                b -> new Key(b.getCurrency(), b.getEventId())).entrySet().stream()
                .map(e -> new Refunds(e.getKey().currency(), e.getKey().eventId(), e.getValue().size(),
                        sum(e.getValue(), Booking::getTotalAmount))).toList();
    }

    @Override
    public List<TicketTypeSales> ticketTypes(ReportScope scope, boolean byName) {
        record Key(String currency, UUID categoryId, String categoryName, UUID tierId, String tierName,
                   boolean fullPrice) { }
        Map<Key, List<BookingItem>> groups = new LinkedHashMap<>();
        confirmed(scope).forEach(b -> items(b).forEach(i -> groups.computeIfAbsent(new Key(b.getCurrency(),
                byName ? null : i.getCategoryId(), i.getCategoryName(), byName ? null : i.getPriceTierId(),
                i.getPriceTierName(), i.getPriceTierId() == null), k -> new ArrayList<>()).add(i)));
        return groups.entrySet().stream().map(e -> new TicketTypeSales(e.getKey().currency(),
                e.getKey().categoryId(), e.getKey().categoryName(), e.getKey().tierId(), e.getKey().tierName(),
                e.getKey().fullPrice(), e.getValue().size(), sum(e.getValue(), BookingItem::getPriceAtBooking)))
                .toList();
    }

    @Override
    public List<AddOnSales> addOns(ReportScope scope) {
        record Key(String currency, UUID eventId, UUID addOnId, String name, String categoryName) { }
        Map<Key, List<BookingAddOnDTO>> groups = new LinkedHashMap<>();
        Map<Key, Long> latest = new LinkedHashMap<>();
        long[] place = {0};
        confirmed(scope).forEach(b -> items(b).filter(i -> i.getAddOns() != null)
                .forEach(i -> i.getAddOns().forEach(a -> {
                    Key key = new Key(b.getCurrency(), b.getEventId(), a.getAddOnId(), a.getName(),
                            i.getCategoryName());
                    groups.computeIfAbsent(key, k -> new ArrayList<>()).add(a);
                    latest.put(key, ++place[0]);
                })));
        return groups.entrySet().stream().map(e -> new AddOnSales(e.getKey().currency(), e.getKey().eventId(),
                e.getKey().addOnId(), e.getKey().name(), e.getKey().categoryName(), e.getValue().size(),
                sum(e.getValue(), BookingAddOnDTO::getPrice), latest.get(e.getKey()))).toList();
    }

    @Override
    public List<CashByPerson> cashByPerson(ReportScope scope) {
        record Key(boolean handedBack, String name, UUID agentId, String currency) { }
        Map<Key, List<Move>> groups = new LinkedHashMap<>();
        moves(scope).forEach(m -> groups.computeIfAbsent(new Key(m.handedBack(), m.name(),
                m.booking().getSoldByAgentId(), m.booking().getCurrency()), k -> new ArrayList<>()).add(m));
        return groups.entrySet().stream().map(e -> new CashByPerson(e.getKey().handedBack(), e.getKey().name(),
                e.getKey().agentId(), e.getKey().currency(), e.getValue().size(),
                e.getValue().stream().mapToLong(m -> items(m.booking()).count()).sum(),
                sum(e.getValue(), m -> m.booking().getTotalAmount()))).toList();
    }

    @Override
    public List<CashMove> cashMoves(ReportScope scope, int limit) {
        return moves(scope).stream()
                .sorted(Comparator.comparing(Move::at).thenComparing(Move::handedBack).reversed()
                        .thenComparing(m -> m.booking().getId().toString()))
                .limit(limit)
                .map(m -> new CashMove(m.handedBack(), m.at(), m.name(), m.booking().getId(),
                        m.booking().getConfirmationNumber(), m.booking().getEventId(), m.booking().getCustomerName(),
                        items(m.booking()).count(), m.booking().getTotalAmount(),
                        m.handedBack() ? m.booking().getVoidReason() : null, m.booking().getCurrency()))
                .toList();
    }

    private record Move(Booking booking, boolean handedBack, LocalDateTime at, String name) {
    }

    /** Cash sales on the day the cash was taken, voids on the day it was handed back. */
    private List<Move> moves(ReportScope scope) {
        List<Move> moves = new ArrayList<>();
        owned(scope).filter(b -> b.getSoldByUserUuid() != null && "CASH".equals(b.getPaymentRail())).forEach(b -> {
            if (made(b, scope)) {
                moves.add(new Move(b, false, b.getCreatedAt(), b.getSoldByName()));
            }
            if (voided(b, scope)) {
                moves.add(new Move(b, true, b.getVoidedAt(),
                        b.getSoldByAgentId() == null ? b.getVoidedByName() : b.getSoldByName()));
            }
        });
        return moves;
    }

    @Override
    public List<AgentTotals> agentTotals(ReportScope scope, UUID seller) {
        record Key(UUID agentId, String currency) { }
        return group(soldByAgents(scope, seller), b -> new Key(b.getSoldByAgentId(), b.getCurrency()))
                .entrySet().stream().map(e -> {
                    List<Booking> made = e.getValue().stream().filter(b -> made(b, scope)).toList();
                    List<Booking> paid = made.stream()
                            .filter(b -> b.getStatus() == Booking.BookingStatus.CONFIRMED).toList();
                    Booking named = e.getValue().stream().filter(b -> b.getSoldByName() != null)
                            .reduce((older, newer) -> newer).orElse(null);
                    return new AgentTotals(e.getKey().agentId(), e.getKey().currency(), tickets(paid),
                            sum(made.stream().filter(ReportRowsInMemory::cash).toList(), Booking::getTotalAmount),
                            sum(e.getValue().stream().filter(b -> voided(b, scope)).toList(), Booking::getTotalAmount),
                            sum(paid.stream().filter(b -> !cash(b)).toList(), Booking::getTotalAmount),
                            sum(paid, Booking::getAgentCommissionAmount),
                            named == null ? null : named.getSoldByName(), named == null ? null : named.getCreatedAt());
                }).toList();
    }

    @Override
    public List<AgentSale> agentSales(ReportScope scope, UUID seller, int limit) {
        return soldByAgents(scope, seller)
                .sorted(Comparator.comparing(Booking::getCreatedAt).reversed()
                        .thenComparing(b -> b.getId().toString()))
                .limit(limit)
                .map(b -> new AgentSale(b.getId(), b.getConfirmationNumber(), b.getEventId(), b.getCreatedAt(),
                        b.getCustomerName(), b.getPhoneNumber(), items(b).count(), b.getTotalAmount(),
                        b.getPaymentRail(), b.getStatus(), b.getCancelReason() == Booking.CancelReason.CASH_VOIDED,
                        b.getAgentCommissionPercent(), b.getAgentCommissionAmount(), b.getCurrency()))
                .toList();
    }

    private Stream<Booking> soldByAgents(ReportScope scope, UUID seller) {
        return owned(scope).filter(b -> b.getSoldByAgentId() != null)
                .filter(b -> seller == null || seller.equals(b.getSoldByUserUuid()))
                .filter(b -> made(b, scope) || within(b.getVoidedAt(), scope));
    }

    @Override
    public long countConfirmed(ReportScope scope) {
        return confirmed(scope).count();
    }

    @Override
    public LedgerPage confirmedPage(ReportScope scope, LedgerPlace place, int size) {
        List<Booking> page = confirmed(scope)
                .sorted(Comparator.comparing(Booking::getCreatedAt).thenComparing(b -> b.getId().toString()))
                .filter(b -> place == null || b.getCreatedAt().isAfter(place.createdAt())
                        || b.getCreatedAt().equals(place.createdAt())
                        && b.getId().toString().compareTo(place.bookingId().toString()) > 0)
                .limit(size).toList();
        return new LedgerPage(page, page.size() < size ? null
                : new LedgerPlace(page.get(size - 1).getCreatedAt(), page.get(size - 1).getId()));
    }

    @Override
    public long countConfirmedTickets(ReportScope scope) {
        return tickets(confirmed(scope).toList());
    }

    @Override
    public List<TermsAccepted> termsAccepted(ReportScope scope) {
        return confirmed(scope).filter(b -> b.getTermsVersion() != null && items(b).findAny().isPresent())
                .collect(Collectors.groupingBy(Booking::getTermsVersion, Collectors.counting()))
                .entrySet().stream().sorted(Map.Entry.<Integer, Long>comparingByKey().reversed())
                .map(e -> new TermsAccepted(e.getKey(), e.getValue())).toList();
    }

    @Override
    public void forEachAnswers(ReportScope scope, BiConsumer<UUID, String> each) {
        confirmed(scope).sorted(Comparator.comparing(Booking::getCreatedAt).reversed())
                .flatMap(b -> items(b).sorted(Comparator.comparing(i -> i.getId().toString())))
                .filter(i -> i.getAnswersCiphertext() != null)
                .forEach(i -> each.accept(i.getId(), i.getAnswersCiphertext()));
    }

    // ---- the scope -----------------------------------------------------------------

    private Stream<Booking> confirmed(ReportScope scope) {
        return owned(scope).filter(b -> b.getStatus() == Booking.BookingStatus.CONFIRMED && made(b, scope));
    }

    private Stream<Booking> owned(ReportScope scope) {
        return bookings.stream()
                .filter(b -> scope.organizerUuid() == null || scope.organizerUuid().equals(b.getTenantUserUuid()))
                .filter(b -> scope.eventIds() == null || scope.eventIds().contains(b.getEventId()));
    }

    private static boolean made(Booking b, ReportScope scope) {
        return within(b.getCreatedAt(), scope);
    }

    private static boolean voided(Booking b, ReportScope scope) {
        return b.getCancelReason() == Booking.CancelReason.CASH_VOIDED && within(b.getVoidedAt(), scope);
    }

    private static boolean within(LocalDateTime at, ReportScope scope) {
        return at != null && (scope.start() == null || !at.isBefore(scope.start()))
                && (scope.end() == null || at.isBefore(scope.end()));
    }

    private static boolean cash(Booking b) {
        return "CASH".equals(b.getPaymentRail());
    }

    // ---- adding up --------------------------------------------------------------------

    /** The booking's tickets by their place in it; without one, in the order they are listed. */
    private static Stream<BookingItem> items(Booking b) {
        return b.getItems() == null ? Stream.empty() : b.getItems().stream().sorted(
                Comparator.comparing(BookingItem::getSeatNumber, Comparator.nullsLast(Comparator.naturalOrder())));
    }

    private static long tickets(List<Booking> bookings) {
        return bookings.stream().mapToLong(b -> items(b).count()).sum();
    }

    /** In the order each group first sold. */
    private static <K> Map<K, List<Booking>> group(Stream<Booking> bookings, Function<Booking, K> key) {
        return bookings.collect(Collectors.groupingBy(key, LinkedHashMap::new, Collectors.toList()));
    }

    private static <T> BigDecimal sum(List<T> rows, Function<T, BigDecimal> amount) {
        return rows.stream().map(amount).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
