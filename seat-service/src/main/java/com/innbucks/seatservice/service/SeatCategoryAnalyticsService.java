package com.innbucks.seatservice.service;

import com.innbucks.seatservice.client.BookingServiceClient;
import com.innbucks.seatservice.client.BookingServiceClient.TicketTypeBookings;
import com.innbucks.seatservice.client.EventServiceClient;
import com.innbucks.seatservice.dto.EventAnalyticsDTO;
import com.innbucks.seatservice.entity.Seat;
import com.innbucks.seatservice.entity.SeatCategory;
import com.innbucks.seatservice.entity.SeatCategoryPriceTier;
import com.innbucks.seatservice.repository.SeatCategoryPriceTierRepository;
import com.innbucks.seatservice.repository.SeatCategoryRepository;
import com.innbucks.seatservice.repository.SeatRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Per-event seat and booking analytics for the organizer console.
 *
 * <p><b>No transaction is open during a remote call.</b> {@link #getEventAnalytics}
 * used to be {@code @Transactional(readOnly = true)}, so its two remote calls —
 * the event-service ownership lookup and the booking-service one for the
 * event's bookings — each held a pooled connection for as long as the
 * other service took to answer (up to the client's read timeout). Both now run
 * first, with no transaction; seat-service's own reads (the categories, and the
 * seat-table fallback when booking-service is down) then run in ONE short
 * read-only transaction. Nothing here writes, and the categories and the
 * bookings are read from two databases that were never one snapshot, so the
 * order of the two reads changes nothing in the answer.
 *
 * <p><b>booking-service counts, this service adds nothing up ticket by
 * ticket.</b> An event keeps every ticket ever booked on it, lapsed holds
 * included, so its bookings arrive as totals per ticket type with one page of
 * tickets, never as the whole list.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SeatCategoryAnalyticsService {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    private static final TicketTypeBookings NEVER_BOOKED =
            new TicketTypeBookings(null, 0, 0, 0, 0, 0, 0, null, List.of(), List.of());

    private final SeatCategoryRepository categoryRepository;
    private final SeatRepository seatRepository;
    private final BookingServiceClient bookingServiceClient;
    private final ObjectProvider<EventServiceClient> eventClientProvider;

    /**
     * The cell's currency (TIC-180): the revenue figures count only bookings
     * paid in it. A booking paid in ZWG is reported apart, never added to USD.
     */
    @org.springframework.beans.factory.annotation.Value("${innbucks.currency:USD}")
    private String cellCurrency = "USD";

    /**
     * The read phase's template. A setter so the plain-{@code new} unit tests
     * keep their construction; Spring always calls it, and with none set the
     * reads run inline.
     */
    private TransactionTemplate readTx;

    @Autowired
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.readTx = TransactionPhases.readOnly(transactionManager);
    }

    /**
     * Price tiers, for the projected revenue. A setter (not required) for the
     * same reason as the template: the plain-{@code new} tests, and a mocked
     * bean of this class in a web-slice test, have none. Without it every
     * category projects at its full price.
     */
    private SeatCategoryPriceTierRepository priceTierRepository;

    @Autowired(required = false)
    void setPriceTierRepository(SeatCategoryPriceTierRepository priceTierRepository) {
        this.priceTierRepository = priceTierRepository;
    }

    /** Deliberately NOT {@code @Transactional} — see the class javadoc. */
    public EventAnalyticsDTO getEventAnalytics(UUID eventId,
                                               UUID callerOrganizerUuid,
                                               String requesterEmail,
                                               boolean isAdmin,
                                               int page, int size, String authHeader) {
        if (!isAdmin) {
            requireEventOwnership(eventId, callerOrganizerUuid, requesterEmail, authHeader);
        }
        log.debug("Building event analytics eventId={} page={} size={}", eventId, page, size);

        int safePage = Math.max(0, page);
        int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, size));

        // One booking-service round trip covers every category in the event.
        // Made BEFORE the read transaction opens, so no connection waits on it.
        Optional<List<TicketTypeBookings>> booked =
                bookingServiceClient.fetchTicketTypes(eventId, safePage, safeSize, authHeader);
        boolean reachable = booked.isPresent();
        Map<UUID, TicketTypeBookings> bookingsByCategory = booked.orElseGet(List::of).stream()
                .filter(t -> t.categoryId() != null)
                .collect(Collectors.toMap(TicketTypeBookings::categoryId, Function.identity(), (a, b) -> a));

        // seat-service's own reads, in one short read-only transaction: the
        // categories, and, only when booking-service was unreachable, their
        // seats counted per status.
        record LocalReads(List<SeatCategory> categories, Map<UUID, Map<Seat.SeatStatus, Long>> seats,
                          Map<UUID, List<CategoryPricing.Tier>> tiers) {
        }
        LocalReads local = TransactionPhases.inTransaction(readTx, () -> {
            List<SeatCategory> found = categoryRepository.findByEventIdAndDeletedFalse(eventId);
            return new LocalReads(found, reachable ? Map.of() : seatsByStatus(found), tiersOf(found));
        });
        List<SeatCategory> categories = local.categories();
        List<EventAnalyticsDTO.CategoryAnalytics> blocks = new ArrayList<>(categories.size());
        for (SeatCategory category : categories) {
            TicketTypeBookings bookings = bookingsByCategory.getOrDefault(category.getId(), NEVER_BOOKED);
            blocks.add(EventAnalyticsDTO.CategoryAnalytics.builder()
                    .category(toCategoryInfo(category))
                    .seatStatusCounts(reachable ? seatStatusCounts(category, bookings)
                            : storedSeatStatusCounts(local.seats().getOrDefault(category.getId(), Map.of())))
                    .bookings(bookingStats(bookings, category, safePage, safeSize))
                    .build());
        }
        Map<UUID, BookingServiceClient.PlanSeating> plan = reachable && !categories.isEmpty()
                ? bookingServiceClient.fetchSeatingByCategories(
                        categories.stream().map(SeatCategory::getId).toList()).orElse(Map.of())
                : Map.of();
        followPlan(categories, blocks, plan);
        if (reachable) {
            project(categories, blocks, local.tiers(), plan);
        }

        EventAnalyticsDTO.EventTotals totals = rollUp(categories, blocks);

        return EventAnalyticsDTO.builder()
                .eventId(eventId)
                .categoryCount(categories.size())
                .totals(totals)
                .categories(blocks)
                .bookingServiceReachable(reachable)
                .fetchedAt(LocalDateTime.now(ZoneOffset.UTC))
                .build();
    }

    /**
     * Defense-in-depth ownership check — analytics expose customer emails and
     * revenue, so a non-admin caller must own the event in event-service.
     * Matches the caller's {@code organizerUuid} JWT claim against the
     * event's {@code tenantUserUuid} — the email-as-tenantId comparison
     * worked until event-service V7 (PR #259) dropped the email column.
     */
    private void requireEventOwnership(UUID eventId, UUID callerOrganizerUuid,
                                       String requesterEmail, String authHeader) {
        if (callerOrganizerUuid == null) {
            log.warn("Analytics ownership rejected — caller has no organizerUuid claim eventId={} requesterEmail={}",
                    eventId, requesterEmail);
            throw new AccessDeniedException("You do not own this event");
        }
        EventServiceClient client = eventClientProvider == null
                ? null : eventClientProvider.getIfAvailable();
        if (client == null) {
            log.warn("event-service client unavailable; refusing analytics for eventId={} to non-admin", eventId);
            throw new AccessDeniedException("Cannot verify event ownership");
        }
        var lookup = client.fetchEvent(eventId, authHeader);
        if (lookup.isEmpty()) {
            log.warn("Analytics ownership lookup empty eventId={}", eventId);
            throw new AccessDeniedException("Cannot verify event ownership");
        }
        UUID ownerUuid = lookup.get().getTenantUserUuid();
        if (ownerUuid == null || !ownerUuid.equals(callerOrganizerUuid)) {
            log.warn("Analytics ownership check failed eventId={} requesterEmail={} callerOrganizerUuid={} ownerUuid={}",
                    eventId, requesterEmail, callerOrganizerUuid, ownerUuid);
            throw new AccessDeniedException("You do not own this event");
        }
    }

    /** Each category's tiers, in order; empty for a category with none. */
    private Map<UUID, List<CategoryPricing.Tier>> tiersOf(List<SeatCategory> categories) {
        Map<UUID, List<CategoryPricing.Tier>> tiers = new HashMap<>();
        if (priceTierRepository == null || categories.isEmpty()) {
            return tiers;
        }
        List<UUID> ids = categories.stream().map(SeatCategory::getId).toList();
        for (SeatCategoryPriceTier tier : priceTierRepository.findByCategoryIdInOrderByCategoryIdAscPositionAsc(ids)) {
            tiers.computeIfAbsent(tier.getCategoryId(), k -> new ArrayList<>()).add(CategoryPricing.Tier.of(tier));
        }
        return tiers;
    }

    /**
     * Fill in each category's projected revenue: what it has taken or holds,
     * plus its unsold tickets at the price each would cost now. Runs after the
     * read transaction closed: the tier counts are asked of booking-service,
     * and only for categories that have a quantity-limited tier.
     */
    /**
     * A ticket type sold on a seating plan (TIC-38) counts the plan's places,
     * not the number typed when it was created: its total, what is left
     * (places minus those held, sold or kept off sale) and its potential
     * revenue. Run after the read transaction, from booking-service's answer;
     * with no answer every ticket type keeps its own count.
     */
    private static void followPlan(List<SeatCategory> categories, List<EventAnalyticsDTO.CategoryAnalytics> blocks,
                                   Map<UUID, BookingServiceClient.PlanSeating> plan) {
        for (int i = 0; i < categories.size(); i++) {
            SeatCategory category = categories.get(i);
            BookingServiceClient.PlanSeating seating = plan.get(category.getId());
            if (seating == null) {
                continue;
            }
            EventAnalyticsDTO.CategoryAnalytics block = blocks.get(i);
            int places = (int) Math.min(Integer.MAX_VALUE, seating.places());
            block.getCategory().setTotalSeats(places);
            block.getSeatStatusCounts().setTotal(seating.places());
            block.getSeatStatusCounts().setAvailable(seating.left());
            block.getBookings().setPotentialRevenue(category.getPrice() == null
                    ? null : category.getPrice().multiply(BigDecimal.valueOf(seating.places())));
        }
    }

    private void project(List<SeatCategory> categories, List<EventAnalyticsDTO.CategoryAnalytics> blocks,
                         Map<UUID, List<CategoryPricing.Tier>> tiers,
                         Map<UUID, BookingServiceClient.PlanSeating> plan) {
        List<UUID> counted = tiers.entrySet().stream()
                .filter(e -> e.getValue().stream().anyMatch(t -> t.quantity() != null))
                .map(Map.Entry::getKey)
                .toList();
        Map<UUID, Map<UUID, CategoryPricing.Sold>> sold = counted.isEmpty()
                ? Map.of()
                : bookingServiceClient.fetchTierSoldCounts(counted).orElse(null);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        for (int i = 0; i < categories.size(); i++) {
            SeatCategory category = categories.get(i);
            EventAnalyticsDTO.BookingStats stats = blocks.get(i).getBookings();
            BookingServiceClient.PlanSeating seating = plan.get(category.getId());
            if (seating == null && category.getTotalSeats() == null) {
                continue;
            }
            // On a plan, what is unsold is what is left on it; otherwise seats minus those held or sold.
            EventAnalyticsDTO.SeatStatusCounts seats = blocks.get(i).getSeatStatusCounts();
            long unsold = seating != null ? seating.left()
                    : category.getTotalSeats() - seats.getLocked() - seats.getBooked();
            Map<UUID, CategoryPricing.Sold> soldByTier = sold == null
                    ? null : sold.getOrDefault(category.getId(), Map.of());
            BigDecimal unsoldValue = CategoryPricing.valueIfSoldNow(category.getPrice(),
                    tiers.getOrDefault(category.getId(), List.of()), soldByTier, unsold, now);
            if (unsoldValue != null) {
                stats.setProjectedRevenue(stats.getPendingRevenue().add(stats.getPaidRevenue()).add(unsoldValue));
            }
        }
    }

    private EventAnalyticsDTO.CategoryInfo toCategoryInfo(SeatCategory c) {
        return EventAnalyticsDTO.CategoryInfo.builder()
                .id(c.getId())
                .eventId(c.getEventId())
                .name(c.getName())
                .description(c.getDescription())
                .price(c.getPrice())
                .totalSeats(c.getTotalSeats())
                .cachedAvailableSeats(c.getAvailableSeats())
                .createdAt(c.getCreatedAt())
                .updatedAt(c.getUpdatedAt())
                .build();
    }

    /**
     * What is booked and held as booking-service counts it, and not the seats
     * table's copy, which drifts when a seat's status isn't flipped on confirm
     * or cancel. An infant on a lap takes no seat.
     */
    private static EventAnalyticsDTO.SeatStatusCounts seatStatusCounts(SeatCategory category,
                                                                       TicketTypeBookings bookings) {
        long booked = bookings.paidPlaces();
        long locked = bookings.pendingPlaces();
        long total = category.getTotalSeats() == null ? (booked + locked) : category.getTotalSeats();
        return EventAnalyticsDTO.SeatStatusCounts.builder()
                .total(total)
                .available(Math.max(0L, total - booked - locked))
                .locked(locked)
                .booked(booked)
                .build();
    }

    /** The fallback when booking-service could not be asked: the seats table's own statuses. */
    private static EventAnalyticsDTO.SeatStatusCounts storedSeatStatusCounts(Map<Seat.SeatStatus, Long> seats) {
        long available = seats.getOrDefault(Seat.SeatStatus.AVAILABLE, 0L);
        long locked = seats.getOrDefault(Seat.SeatStatus.LOCKED, 0L);
        long booked = seats.getOrDefault(Seat.SeatStatus.BOOKED, 0L);
        return EventAnalyticsDTO.SeatStatusCounts.builder()
                .total(available + locked + booked)
                .available(available)
                .locked(locked)
                .booked(booked)
                .build();
    }

    private Map<UUID, Map<Seat.SeatStatus, Long>> seatsByStatus(List<SeatCategory> categories) {
        Map<UUID, Map<Seat.SeatStatus, Long>> seats = new HashMap<>();
        if (!categories.isEmpty()) {
            for (SeatRepository.StatusCount c : seatRepository.countStatuses(
                    categories.stream().map(SeatCategory::getId).toList())) {
                seats.computeIfAbsent(c.getCategoryId(), k -> new EnumMap<>(Seat.SeatStatus.class))
                        .put(c.getStatus(), c.getSeatCount());
            }
        }
        return seats;
    }

    /**
     * A category's bookings. The counts and revenue are of all of them, so they
     * don't change as the consumer pages through {@code items}. Revenue counts
     * only the cell currency's bookings; the others are listed apart (TIC-180).
     */
    private EventAnalyticsDTO.BookingStats bookingStats(TicketTypeBookings bookings, SeatCategory category, int page,
                                                        int size) {
        String cell = cell();
        BigDecimal pending = BigDecimal.ZERO;
        BigDecimal paid = BigDecimal.ZERO;
        List<EventAnalyticsDTO.CurrencyRevenue> others = new ArrayList<>();
        for (TicketTypeBookings.Revenue r : bookings.revenue()) {
            if (cell.equals(r.currency())) {
                pending = r.pending();
                paid = r.paid();
            } else {
                others.add(EventAnalyticsDTO.CurrencyRevenue.builder().currency(r.currency())
                        .pendingRecords((int) r.pendingTickets()).pendingRevenue(r.pending())
                        .paidRecords((int) r.paidTickets()).paidRevenue(r.paid()).build());
            }
        }
        return EventAnalyticsDTO.BookingStats.builder()
                .totalRecords((int) bookings.tickets())
                .pendingRecords((int) bookings.pendingTickets())
                .paidRecords((int) bookings.paidTickets())
                .cancelledRecords((int) bookings.cancelledTickets())
                .pendingRevenue(pending)
                .paidRevenue(paid)
                .potentialRevenue(potentialRevenue(category))
                .mostRecentBookingAt(bookings.lastBookedAt())
                .currency(cell)
                .otherCurrencies(others)
                .pageNumber(page)
                .pageSize(size)
                .totalPages((int) ((bookings.tickets() + size - 1) / size))
                .items(bookings.items())
                .build();
    }

    private String cell() {
        return cellCurrency == null || cellCurrency.isBlank()
                ? "USD" : cellCurrency.strip().toUpperCase(java.util.Locale.ROOT);
    }

    /** The categories' other-currency revenue added up per currency (never into the cell's). */
    private static List<EventAnalyticsDTO.CurrencyRevenue> rollUpOtherCurrencies(
            List<EventAnalyticsDTO.CategoryAnalytics> blocks) {
        Map<String, EventAnalyticsDTO.CurrencyRevenue> byCurrency = new java.util.TreeMap<>();
        for (EventAnalyticsDTO.CategoryAnalytics block : blocks) {
            List<EventAnalyticsDTO.CurrencyRevenue> others = block.getBookings().getOtherCurrencies();
            if (others == null) {
                continue;
            }
            for (EventAnalyticsDTO.CurrencyRevenue r : others) {
                EventAnalyticsDTO.CurrencyRevenue t = byCurrency.computeIfAbsent(r.getCurrency(), k ->
                        EventAnalyticsDTO.CurrencyRevenue.builder().currency(k)
                                .pendingRevenue(BigDecimal.ZERO).paidRevenue(BigDecimal.ZERO).build());
                t.setPendingRecords(t.getPendingRecords() + r.getPendingRecords());
                t.setPaidRecords(t.getPaidRecords() + r.getPaidRecords());
                t.setPendingRevenue(t.getPendingRevenue().add(r.getPendingRevenue()));
                t.setPaidRevenue(t.getPaidRevenue().add(r.getPaidRevenue()));
            }
        }
        return new ArrayList<>(byCurrency.values());
    }

    private static BigDecimal potentialRevenue(SeatCategory category) {
        if (category.getPrice() == null || category.getTotalSeats() == null) {
            return null;
        }
        return category.getPrice().multiply(BigDecimal.valueOf(category.getTotalSeats()));
    }

    private EventAnalyticsDTO.EventTotals rollUp(
            List<SeatCategory> categories, List<EventAnalyticsDTO.CategoryAnalytics> blocks) {
        long totalSeats = 0, available = 0, locked = 0, booked = 0;
        int totalBookings = 0, pendingBookings = 0, paidBookings = 0, cancelledBookings = 0;
        BigDecimal pendingRevenue = BigDecimal.ZERO;
        BigDecimal paidRevenue = BigDecimal.ZERO;
        BigDecimal potential = BigDecimal.ZERO;
        BigDecimal projected = BigDecimal.ZERO;
        LocalDateTime mostRecent = null;

        for (EventAnalyticsDTO.CategoryAnalytics block : blocks) {
            EventAnalyticsDTO.SeatStatusCounts s = block.getSeatStatusCounts();
            totalSeats += s.getTotal();
            available  += s.getAvailable();
            locked     += s.getLocked();
            booked     += s.getBooked();

            EventAnalyticsDTO.BookingStats b = block.getBookings();
            totalBookings     += b.getTotalRecords();
            pendingBookings   += b.getPendingRecords();
            paidBookings      += b.getPaidRecords();
            cancelledBookings += b.getCancelledRecords();
            if (b.getPendingRevenue() != null)   pendingRevenue = pendingRevenue.add(b.getPendingRevenue());
            if (b.getPaidRevenue() != null)      paidRevenue    = paidRevenue.add(b.getPaidRevenue());
            if (b.getPotentialRevenue() != null) potential      = potential.add(b.getPotentialRevenue());
            projected = projected == null || b.getProjectedRevenue() == null
                    ? null : projected.add(b.getProjectedRevenue());
            if (b.getMostRecentBookingAt() != null
                    && (mostRecent == null || b.getMostRecentBookingAt().isAfter(mostRecent))) {
                mostRecent = b.getMostRecentBookingAt();
            }
        }

        return EventAnalyticsDTO.EventTotals.builder()
                .totalSeats(totalSeats)
                .availableSeats(available)
                .lockedSeats(locked)
                .bookedSeats(booked)
                .totalBookings(totalBookings)
                .pendingBookings(pendingBookings)
                .paidBookings(paidBookings)
                .cancelledBookings(cancelledBookings)
                .pendingRevenue(pendingRevenue)
                .paidRevenue(paidRevenue)
                .potentialRevenue(categories.isEmpty() ? null : potential)
                .projectedRevenue(categories.isEmpty() ? null : projected)
                .mostRecentBookingAt(mostRecent)
                .currency(cell())
                .otherCurrencies(rollUpOtherCurrencies(blocks))
                .build();
    }
}
