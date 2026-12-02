package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.dto.SeatingGateDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.service.StockLedger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Selling tickets on a PUBLISHED seating plan (TIC-40).
 *
 * <p><b>Two phases, like every booking.</b> {@link #forSale} runs before the
 * booking's transaction, with none open: it reads the plan and its approved
 * map (a remote call, cached) and checks what the request names. Everything
 * else runs inside the booking's (or the confirm's, the release's)
 * transaction.
 *
 * <p><b>Lock order</b>, on top of {@link StockLedger}'s: the event's seating
 * lock ({@link SeatingPlanRepository#lockEventShared}; a plan change takes it
 * exclusive), then one lock per ticket type
 * ({@link SeatingPlanRepository#lockTicketType}, ascending key), then the
 * count stock rows (ascending block id) and the claims. A sale takes the
 * seating lock first, before a sales agent's lock; a confirm, release or
 * resurrect takes it after the booking row. Nothing waits for a booking row
 * while holding one of these, so no cycle.
 *
 * <p><b>What the ticket-type lock buys.</b> Two bookings of one ticket type
 * pick seats one after the other, so they never pick the same seat (the
 * unique claim is the backstop, never the mechanism). And a ticket type's
 * price tiers, add-on limits and promo uses are counted with no ticket of it
 * able to commit, cancel or expire meanwhile: what {@code category_inventory}'s
 * row lock does for an event with no plan, whose counter a plan event never
 * uses.
 */
@Service
@Slf4j
public class SeatingSale {

    public static final String NOT_PUBLISHED = "SEATING_PLAN_NOT_PUBLISHED";
    public static final String PLAN_CHANGED = "SEATING_PLAN_CHANGED";
    public static final String NOT_ON_PLAN = "NOT_ON_SEATING_PLAN";
    public static final String SECTION_NOT_ON_SALE = "SECTION_NOT_ON_SALE";
    public static final String SECTION_SOLD_OUT = "SECTION_SOLD_OUT";
    public static final String TICKET_TYPE_SOLD_OUT = "TICKET_TYPE_SOLD_OUT";
    public static final String SEAT_NOT_ON_SALE = "SEAT_NOT_ON_SALE";
    public static final String SEAT_TAKEN = "SEAT_TAKEN";

    static final String NOT_PUBLISHED_MESSAGE =
            "Tickets for this event go on sale once its seating plan is published. Please check back soon.";
    static final String PLAN_CHANGED_MESSAGE =
            "The seating plan for this event changed just now. Please try again.";

    /** The ticket-type lock's namespace: "SEAT". The two-integer form never meets a one-key lock. */
    static final int TICKET_TYPE_LOCK_NAMESPACE = 0x53454154;

    private final SeatingPlanRepository plans;
    private final SeatingPlanBlockRepository blocks;
    private final SeatingClaimRepository claims;
    private final SeatingCountStockRepository countStock;
    private final SeatingMapReader maps;
    private final boolean enabled;

    public SeatingSale(SeatingPlanRepository plans, SeatingPlanBlockRepository blocks,
                       SeatingClaimRepository claims, SeatingCountStockRepository countStock,
                       SeatingMapReader maps, @Value("${bookings.seating.enabled:true}") boolean enabled) {
        this.plans = plans;
        this.blocks = blocks;
        this.claims = claims;
        this.countStock = countStock;
        this.maps = maps;
        this.enabled = enabled;
    }

    /**
     * One requested ticket: its ticket type, the section it asks for (null =
     * anywhere) and the seat or unit it names (null = best available), as typed.
     */
    public record TicketWant(UUID categoryId, String sectionCode, String seatKey) {

        public TicketWant(UUID categoryId, String sectionCode) {
            this(categoryId, sectionCode, null);
        }
    }

    /**
     * Where one ticket goes: its block, its section, its seat or unit (null when
     * sold by count), and the gates that serve the section (TIC-43).
     */
    public record Seat(UUID blockId, String sectionCode, String seatKey, List<SeatingGateDTO> gates, String label) {

        public Seat(UUID blockId, String sectionCode, String seatKey, List<SeatingGateDTO> gates) {
            this(blockId, sectionCode, seatKey, gates, null);
        }

        public Seat(UUID blockId, String sectionCode, String seatKey) {
            this(blockId, sectionCode, seatKey, List.of(), null);
        }

        /** What {@code booking_items.row_label} holds: the seat's row, the unit, or "GA" when by count. */
        public String rowLabel() {
            if (seatKey == null) {
                return "GA";
            }
            String[] parts = seatKey.split(":", -1);
            return parts.length >= 2 ? parts[1] : "GA";
        }
    }

    /**
     * What the booking was priced against: the published plan as it was read
     * before the transaction opened. The transaction refuses it (409
     * {@value #PLAN_CHANGED}) if the plan moved on since.
     */
    public record SalePlan(UUID planId, long revision, SeatingMap map, List<SeatingPlanBlock> blocks,
                           Map<Integer, String> namedSeats) {

        public SalePlan(UUID planId, long revision, SeatingMap map, List<SeatingPlanBlock> blocks) {
            this(planId, revision, map, blocks, Map.of());
        }
    }

    // ---- Before the transaction -------------------------------------------

    /**
     * The event's published plan for a booking, checked against what the
     * request names; empty when the event has no plan (a category booking, as
     * before). No transaction may be open: the map is read from event-service.
     *
     * <ul>
     *   <li>a section named on an event with no plan: 400 {@value #SECTION_NOT_ON_SALE};</li>
     *   <li>a plan, and seat sales switched off on this cell: 409 {@code SEATED_EVENT}, as before TIC-40;</li>
     *   <li>a plan still a draft: 409 {@value #NOT_PUBLISHED};</li>
     *   <li>a ticket type the plan does not sell: 400 {@value #NOT_ON_PLAN};</li>
     *   <li>a section not on the map, or where the plan sells none of that type: 400 {@value #SECTION_NOT_ON_SALE}.</li>
     * </ul>
     */
    public Optional<SalePlan> forSale(UUID eventId, List<TicketWant> wants, Map<UUID, String> categoryNames) {
        Optional<SeatingPlan> found = plans.findByEventId(eventId);
        if (found.isEmpty()) {
            for (TicketWant w : wants) {
                if (w.sectionCode() != null && !w.sectionCode().isBlank()) {
                    throw new ApiProblemException(HttpStatus.BAD_REQUEST, SECTION_NOT_ON_SALE,
                            "This event isn't sold by section. Leave the section out.");
                }
                if (w.seatKey() != null && !w.seatKey().isBlank()) {
                    throw new ApiProblemException(HttpStatus.BAD_REQUEST, SEAT_NOT_ON_SALE,
                            "This event isn't sold by seat. Leave the seat out.");
                }
            }
            return Optional.empty();
        }
        SeatingPlan plan = found.get();
        if (!enabled) {
            throw new ApiProblemException(HttpStatus.CONFLICT, SeatingPlanService.SEATED_EVENT,
                    "This event is sold by seat. Choose your seats to book.");
        }
        if (plan.getStatus() != SeatingPlanStatus.PUBLISHED) {
            throw new ApiProblemException(HttpStatus.CONFLICT, NOT_PUBLISHED, NOT_PUBLISHED_MESSAGE);
        }
        SeatingMap map = maps.approved(plan.getLayoutVersionId());
        List<SeatingPlanBlock> planBlocks = List.copyOf(blocks.findByPlanIdOrderByPosition(plan.getId()));
        Map<Integer, String> namedSeats = new LinkedHashMap<>();
        for (int index = 0; index < wants.size(); index++) {
            TicketWant w = wants.get(index);
            List<SeatingPlanBlock> ofType = planBlocks.stream()
                    .filter(b -> b.getCategoryId().equals(w.categoryId())).toList();
            String name = categoryNames.getOrDefault(w.categoryId(), "This ticket type");
            if (ofType.isEmpty()) {
                throw new ApiProblemException(HttpStatus.BAD_REQUEST, NOT_ON_PLAN,
                        "\"" + name + "\" isn't sold on this event's seating plan. Please choose another ticket type.",
                        Map.<String, Object>of("categoryId", w.categoryId()));
            }
            if (w.sectionCode() != null && !w.sectionCode().isBlank()) {
                String section = w.sectionCode().trim();
                boolean sells = map.section(section) != null
                        && ofType.stream().anyMatch(b -> b.getSectionCode().equalsIgnoreCase(section));
                if (!sells) {
                    throw new ApiProblemException(HttpStatus.BAD_REQUEST, SECTION_NOT_ON_SALE,
                            "Section " + section + " doesn't sell \"" + name + "\" tickets. Please choose another "
                                    + "section, or leave it out.",
                            Map.<String, Object>of("categoryId", w.categoryId(), "sectionCode", section));
                }
            }
            if (w.seatKey() != null && !w.seatKey().isBlank()) {
                String typed = w.seatKey().trim();
                String key = canonicalKey(map, typed);
                boolean sells = key != null
                        && ofType.stream().anyMatch(b -> !b.isCountBlock() && rows(map, b).stream()
                                .anyMatch(row -> row.contains(key)));
                if (!sells) {
                    throw new ApiProblemException(HttpStatus.BAD_REQUEST, SEAT_NOT_ON_SALE,
                            "Seat " + typed + " isn't sold as \"" + name + "\". Please choose another seat, or "
                                    + "leave it out for the best available.",
                            Map.<String, Object>of("categoryId", w.categoryId(), "seatKey", typed));
                }
                if (w.sectionCode() != null && !w.sectionCode().isBlank()
                        && !key.split(":", -1)[0].equalsIgnoreCase(w.sectionCode().trim())) {
                    throw new ApiProblemException(HttpStatus.BAD_REQUEST, SEAT_NOT_ON_SALE,
                            "Seat " + typed + " isn't in section " + w.sectionCode().trim() + ".",
                            Map.<String, Object>of("categoryId", w.categoryId(), "seatKey", typed));
                }
                if (namedSeats.containsValue(key)) {
                    throw new ApiProblemException(HttpStatus.BAD_REQUEST, SEAT_NOT_ON_SALE,
                            "Seat " + key + " is named twice. Each ticket needs its own seat.",
                            Map.<String, Object>of("categoryId", w.categoryId(), "seatKey", key));
                }
                namedSeats.put(index, key);
            }
        }
        return Optional.of(new SalePlan(plan.getId(), plan.getRevision(), map, planBlocks,
                Map.copyOf(namedSeats)));
    }

    // ---- In the booking's transaction -------------------------------------

    /**
     * Takes the event's seating lock (shared) for a new booking and checks the
     * plan has not changed since {@link #forSale} read it: one appeared, went,
     * was edited, published or unpublished. Any of those is 409
     * {@value #PLAN_CHANGED}; trying again reads the new plan. The lock holds
     * until the booking commits, so a plan saved at the same moment waits for
     * it and then counts it.
     */
    public void lockForBooking(UUID eventId, SalePlan snapshot) {
        plans.lockEventShared(eventId);
        Optional<SeatingPlan> now = plans.findByEventId(eventId);
        boolean same = snapshot == null
                ? now.isEmpty()
                : now.isPresent() && now.get().getId().equals(snapshot.planId())
                        && now.get().getRevision() == snapshot.revision()
                        && now.get().getStatus() == SeatingPlanStatus.PUBLISHED;
        if (!same) {
            log.warn("Booking refused, the seating plan changed since it was read eventId={} hadPlan={} hasPlan={}",
                    eventId, snapshot != null, now.isPresent());
            throw new ApiProblemException(HttpStatus.CONFLICT, PLAN_CHANGED, PLAN_CHANGED_MESSAGE);
        }
    }

    /**
     * Picks and holds a place for every wanted ticket (in request order), under
     * the ticket types' locks. Count places are held here; seats and units are
     * claimed by {@link #recordClaims} once the tickets exist. Not enough
     * places is 409 {@value #SECTION_SOLD_OUT} (a section was named) or
     * {@value #TICKET_TYPE_SOLD_OUT}, and rolls the whole booking back.
     */
    public List<Seat> hold(SalePlan plan, List<TicketWant> wants, Map<UUID, String> categoryNames) {
        Set<UUID> types = wants.stream().map(TicketWant::categoryId).collect(Collectors.toSet());
        lockTicketTypes(types);

        List<SeatingPlanBlock> candidates = plan.blocks().stream()
                .filter(b -> types.contains(b.getCategoryId())).toList();
        Map<UUID, SeatingCountStock> counts = countStock.findAllById(candidates.stream()
                        .filter(SeatingPlanBlock::isCountBlock).map(SeatingPlanBlock::getId).toList())
                .stream().collect(Collectors.toMap(SeatingCountStock::getBlockId, Function.identity()));
        List<UUID> seatBlockIds = candidates.stream().filter(b -> !b.isCountBlock())
                .map(SeatingPlanBlock::getId).toList();
        Set<String> taken = seatBlockIds.isEmpty() ? Set.of()
                : new HashSet<>(claims.placeKeysInBlocks(seatBlockIds));

        List<SeatAllocator.Stock> stocks = new ArrayList<>(candidates.size());
        for (SeatingPlanBlock b : candidates) {
            if (b.isCountBlock()) {
                SeatingCountStock s = counts.get(b.getId());
                int free = s == null ? 0 : s.getCapacity() - s.getSold() - s.getHeld();
                stocks.add(SeatAllocator.Stock.count(b.getId(), b.getCategoryId(), b.getSectionCode(), free));
            } else {
                stocks.add(SeatAllocator.Stock.seats(b.getId(), b.getCategoryId(), b.getSectionCode(),
                        rows(plan.map(), b), taken, grid(plan.map(), b)));
            }
        }
        List<SeatAllocator.Want> asked = new ArrayList<>(wants.size());
        for (int i = 0; i < wants.size(); i++) {
            TicketWant w = wants.get(i);
            String section = w.sectionCode() == null || w.sectionCode().isBlank() ? null : w.sectionCode().trim();
            asked.add(new SeatAllocator.Want(i, w.categoryId(), section, plan.namedSeats().get(i)));
        }
        SeatAllocator.Placement[] placed;
        try {
            placed = SeatAllocator.allocate(asked, stocks);
        } catch (SeatAllocator.SoldOut out) {
            throw soldOut(out.categoryId(), out.sectionCode(), categoryNames);
        } catch (SeatAllocator.SeatTaken gone) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("seatKey", gone.taken().get(0));
            data.put("seatKeys", gone.taken());
            data.put("nearby", gone.nearby());
            String which = gone.taken().size() == 1 ? "Seat " + gone.taken().get(0) + " was"
                    : "Seats " + String.join(", ", gone.taken()) + " were";
            throw new ApiProblemException(HttpStatus.CONFLICT, SEAT_TAKEN,
                    which + " just taken. Please choose another seat.", data);
        }

        SortedMap<UUID, Integer> held = new TreeMap<>(StockLedger.CATEGORY_ORDER);
        List<Seat> seats = new ArrayList<>(placed.length);
        for (SeatAllocator.Placement p : placed) {
            seats.add(new Seat(p.blockId(), p.sectionCode(), p.placeKey(), plan.map().gatesOf(p.sectionCode()),
                    plan.map().placeLabel(p.sectionCode(), p.placeKey())));
            if (p.placeKey() == null) {
                held.merge(p.blockId(), 1, Integer::sum);
            }
        }
        held.forEach((blockId, n) -> {
            if (countStock.hold(blockId, n) == 0) {
                // The ticket-type lock makes this impossible: nothing else holds places of the type meanwhile.
                SeatingPlanBlock b = candidates.stream().filter(c -> c.getId().equals(blockId)).findFirst()
                        .orElseThrow();
                throw soldOut(b.getCategoryId(), b.getSectionCode(), categoryNames);
            }
        });
        return seats;
    }

    /** Claims the booking's seats and units, held until it is paid or released. */
    public void recordClaims(Booking booking, List<BookingItem> items) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<SeatingClaim> rows = new ArrayList<>();
        for (BookingItem item : items) {
            if (item.getSeatKey() != null) {
                rows.add(SeatingClaim.builder()
                        .id(UUID.randomUUID())
                        .eventId(booking.getEventId())
                        .placeKey(item.getSeatKey())
                        .blockId(item.getSeatingBlockId())
                        .status(SeatingClaim.Status.HELD)
                        .bookingId(booking.getId())
                        .bookingItemId(item.getId())
                        .createdAt(now)
                        .updatedAt(now)
                        .build());
            }
        }
        if (!rows.isEmpty()) {
            claims.saveAllAndFlush(rows);
        }
    }

    // ---- Confirm, release, resurrect (the caller holds the booking row) ----

    /** A paid booking's held places become sold. */
    public void confirmHeld(Booking booking) {
        List<BookingItem> seated = seated(booking);
        if (seated.isEmpty()) {
            return;
        }
        lockForChange(booking.getEventId(), seated);
        countsByBlock(seated).forEach((blockId, n) -> {
            if (countStock.sellHeld(blockId, n) == 0) {
                log.error("Seated confirm found fewer held places than the booking holds bookingId={} blockId={} n={}",
                        booking.getId(), blockId, n);
            }
        });
        int sold = claims.sellHeld(booking.getId(), LocalDateTime.now(ZoneOffset.UTC));
        log.info("Seated booking paid bookingId={} seatsSold={} counted={}", booking.getId(), sold,
                seated.size() - sold);
    }

    /**
     * A cancelled, expired, reversed or voided booking's places go back on
     * sale. {@code wasConfirmed}: whether its places were sold (a paid booking)
     * or only held; a count block keeps the two apart.
     */
    public void release(Booking booking, boolean wasConfirmed) {
        List<BookingItem> seated = seated(booking);
        if (seated.isEmpty()) {
            return;
        }
        lockForChange(booking.getEventId(), seated);
        countsByBlock(seated).forEach((blockId, n) -> {
            int changed = wasConfirmed ? countStock.releaseSold(blockId, n) : countStock.releaseHeld(blockId, n);
            if (changed == 0) {
                log.error("Seated release found fewer places than the booking holds bookingId={} blockId={} n={} "
                        + "wasConfirmed={}", booking.getId(), blockId, n, wasConfirmed);
            }
        });
        int freed = claims.releaseBooking(booking.getId());
        log.info("Seated booking released bookingId={} seatsFreed={} wasConfirmed={}", booking.getId(), freed,
                wasConfirmed);
    }

    /**
     * Takes a cancelled booking's places back, as sold, for a late payment
     * (H2). Every seat must still be free and still in its block, and every
     * count block must have room; else nothing is taken and the answer is
     * false (the caller refuses the confirm, rolling back).
     *
     * <p>"Still in its block" is read from the block as it now is (its kind,
     * section and places); a seat removed from the map itself by a later
     * layout version is not caught here.
     */
    public boolean reclaimSold(Booking booking) {
        List<BookingItem> seated = seated(booking);
        if (seated.isEmpty()) {
            return true;
        }
        lockForChange(booking.getEventId(), seated);
        Map<UUID, SeatingPlanBlock> byId = blocks.findAllById(seated.stream()
                        .map(BookingItem::getSeatingBlockId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(SeatingPlanBlock::getId, Function.identity()));
        List<String> keys = new ArrayList<>();
        for (BookingItem item : seated) {
            SeatingPlanBlock block = byId.get(item.getSeatingBlockId());
            if (block == null || !block.getCategoryId().equals(item.getCategoryId())
                    || (item.getSeatKey() == null) != block.isCountBlock()
                    || (item.getSeatKey() != null && !stillIn(block, item.getSeatKey()))) {
                log.warn("Seated resurrect refused, the ticket's place is no longer on the plan bookingId={} "
                        + "itemId={}", booking.getId(), item.getId());
                return false;
            }
            if (item.getSeatKey() != null) {
                keys.add(item.getSeatKey());
            }
        }
        if (!keys.isEmpty() && !claims.takenAmong(booking.getEventId(), keys).isEmpty()) {
            log.warn("Seated resurrect refused, a seat was taken since bookingId={}", booking.getId());
            return false;
        }
        for (Map.Entry<UUID, Integer> e : countsByBlock(seated).entrySet()) {
            if (countStock.sell(e.getKey(), e.getValue()) == 0) {
                log.warn("Seated resurrect refused, not enough places left bookingId={} blockId={} n={}",
                        booking.getId(), e.getKey(), e.getValue());
                return false;
            }
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<SeatingClaim> rows = new ArrayList<>();
        for (BookingItem item : seated) {
            if (item.getSeatKey() != null) {
                rows.add(SeatingClaim.builder()
                        .id(UUID.randomUUID())
                        .eventId(booking.getEventId())
                        .placeKey(item.getSeatKey())
                        .blockId(item.getSeatingBlockId())
                        .status(SeatingClaim.Status.SOLD)
                        .bookingId(booking.getId())
                        .bookingItemId(item.getId())
                        .createdAt(now)
                        .updatedAt(now)
                        .build());
            }
        }
        if (!rows.isEmpty()) {
            claims.saveAllAndFlush(rows);
        }
        return true;
    }

    // ---- Helpers ----------------------------------------------------------

    private static List<BookingItem> seated(Booking booking) {
        List<BookingItem> items = booking.getItems();
        return items == null ? List.of() : items.stream().filter(BookingItem::isSeated).toList();
    }

    private void lockForChange(UUID eventId, List<BookingItem> seated) {
        plans.lockEventShared(eventId);
        lockTicketTypes(seated.stream().map(BookingItem::getCategoryId).collect(Collectors.toSet()));
    }

    private void lockTicketTypes(Collection<UUID> types) {
        for (int key : new TreeSet<>(types.stream().map(SeatingSale::ticketTypeLockKey).toList())) {
            plans.lockTicketType(TICKET_TYPE_LOCK_NAMESPACE, key);
        }
    }

    /** One ticket type's lock key; two types sharing a key only queue (the keys are locked ascending). */
    static int ticketTypeLockKey(UUID categoryId) {
        long folded = categoryId.getMostSignificantBits() ^ categoryId.getLeastSignificantBits();
        return (int) (folded ^ (folded >>> 32));
    }

    /** Count tickets per block, in ascending block order. */
    private static SortedMap<UUID, Integer> countsByBlock(List<BookingItem> seated) {
        SortedMap<UUID, Integer> n = new TreeMap<>(StockLedger.CATEGORY_ORDER);
        for (BookingItem item : seated) {
            if (item.getSeatKey() == null) {
                n.merge(item.getSeatingBlockId(), 1, Integer::sum);
            }
        }
        return n;
    }

    /**
     * A typed seat or unit key as the map spells it ({@code n1:a:12} becomes
     * {@code N1:A:12}), or null when the map has no such sellable place (crew
     * seats are not sellable).
     */
    static String canonicalKey(SeatingMap map, String typed) {
        String[] parts = typed.trim().split(":", -1);
        SeatingMap.Section section = parts.length < 2 ? null : map.section(parts[0]);
        if (section == null) {
            return null;
        }
        if (section.type() == SeatingMap.SectionType.DECK) {
            SeatingMap.DeckSeat seat = parts.length == 2 ? section.deckSeat(parts[1]) : null;
            return seat == null || seat.crew() ? null : SeatingMap.deckSeatKey(section.code(), seat.number());
        }
        if (section.type() == SeatingMap.SectionType.UNITS) {
            SeatingMap.Unit unit = parts.length == 2 ? section.unit(parts[1]) : null;
            return unit == null || unit.crew() ? null : SeatingMap.unitKey(section.code(), unit.code());
        }
        if (parts.length != 3) {
            return null;
        }
        SeatingMap.Row row = section.row(parts[1]);
        int number;
        try {
            number = Integer.parseInt(parts[2].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        return row == null || !row.has(number) || row.isCrew(number) ? null
                : SeatingMap.seatKey(section.code(), row.label(), number);
    }

    /**
     * A block's sellable places, run by run, as the map spells their keys: a
     * seated row is split wherever an aisle falls (TIC-132), so a run holds
     * only seats that are next to each other; a units block is one run. A
     * vehicle deck (TIC-74) is split by grid row, and within a row wherever
     * two sellable seats are not in neighbouring columns (an aisle, a door, a
     * crew seat between them).
     */
    static List<List<String>> rows(SeatingMap map, SeatingPlanBlock block) {
        SeatingMap.Section section = map.section(block.getSectionCode());
        if (section == null) {
            return List.of();
        }
        if (section.type() == SeatingMap.SectionType.DECK) {
            Set<String> chosen = block.getKind() == PlanBlockKind.SEATS ? upper(block.getPlaces()) : null;
            List<List<String>> out = new ArrayList<>();
            List<String> run = new ArrayList<>();
            SeatingMap.DeckSeat previous = null;
            for (SeatingMap.DeckSeat seat : section.seats().values()) {
                String key = SeatingMap.deckSeatKey(section.code(), seat.number());
                if (seat.crew() || (chosen != null && !chosen.contains(upper(key)))) {
                    continue;
                }
                boolean nextTo = previous != null && previous.row() == seat.row() && previous.col() + 1 == seat.col();
                if (!nextTo && !run.isEmpty()) {
                    out.add(run);
                    run = new ArrayList<>();
                }
                run.add(key);
                previous = seat;
            }
            if (!run.isEmpty()) {
                out.add(run);
            }
            return out;
        }
        if (section.type() == SeatingMap.SectionType.UNITS) {
            Set<String> chosen = block.getKind() == PlanBlockKind.SECTION ? null : upper(block.getPlaces());
            List<String> row = new ArrayList<>();
            for (SeatingMap.Unit unit : section.units().values()) {
                if (!unit.crew() && (chosen == null || chosen.contains(upper(unit.code())))) {
                    row.add(SeatingMap.unitKey(section.code(), unit.code()));
                }
            }
            return List.of(row);
        }
        Set<String> chosenRows = block.getKind() == PlanBlockKind.ROWS ? upper(block.getPlaces()) : null;
        Set<String> chosenSeats = block.getKind() == PlanBlockKind.SEATS ? upper(block.getPlaces()) : null;
        List<List<String>> out = new ArrayList<>();
        for (SeatingMap.Row row : section.rows().values()) {
            if (chosenRows != null && !chosenRows.contains(upper(row.label()))) {
                continue;
            }
            List<String> keys = new ArrayList<>();
            Integer previous = null;
            for (int n : row.numbers()) {
                if (row.isCrew(n)) {
                    continue;
                }
                String key = SeatingMap.seatKey(section.code(), row.label(), n);
                if (chosenSeats == null || chosenSeats.contains(upper(key))) {
                    if (previous != null && row.aisleBetween(previous, n) && !keys.isEmpty()) {
                        out.add(keys);
                        keys = new ArrayList<>();
                    }
                    keys.add(key);
                    previous = n;
                }
            }
            if (!keys.isEmpty()) {
                out.add(keys);
            }
        }
        return out;
    }

    /** A vehicle deck's seats' grid places (TIC-74), key to {row, column}; empty on every other section. */
    static Map<String, int[]> grid(SeatingMap map, SeatingPlanBlock block) {
        SeatingMap.Section section = map.section(block.getSectionCode());
        if (section == null || section.type() != SeatingMap.SectionType.DECK) {
            return Map.of();
        }
        Map<String, int[]> places = new java.util.HashMap<>();
        for (SeatingMap.DeckSeat seat : section.seats().values()) {
            places.put(SeatingMap.deckSeatKey(section.code(), seat.number()), new int[] {seat.row(), seat.col()});
        }
        return places;
    }

    /** A seat or unit is still sold by the block it was sold from (resurrect). */
    private static boolean stillIn(SeatingPlanBlock block, String key) {
        String[] parts = key.split(":", -1);
        if (!parts[0].equalsIgnoreCase(block.getSectionCode())) {
            return false;
        }
        return switch (block.getKind()) {
            case SECTION -> true;
            case ROWS -> parts.length == 3 && upper(block.getPlaces()).contains(upper(parts[1]));
            case SEATS -> upper(block.getPlaces()).contains(upper(key));
            case UNITS -> parts.length == 2 && upper(block.getPlaces()).contains(upper(parts[1]));
        };
    }

    private static Set<String> upper(List<String> values) {
        Set<String> out = new HashSet<>();
        if (values != null) {
            values.forEach(v -> out.add(upper(v)));
        }
        return out;
    }

    private static String upper(String v) {
        return v == null ? "" : v.trim().toUpperCase(Locale.ROOT);
    }

    private static ApiProblemException soldOut(UUID categoryId, String sectionCode, Map<UUID, String> names) {
        String name = names.getOrDefault(categoryId, "these");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("categoryId", categoryId);
        if (sectionCode != null) {
            data.put("sectionCode", sectionCode);
            return new ApiProblemException(HttpStatus.CONFLICT, SECTION_SOLD_OUT,
                    "Not enough \"" + name + "\" tickets left in section " + sectionCode
                            + ". Please choose fewer tickets or another section.", data);
        }
        return new ApiProblemException(HttpStatus.CONFLICT, TICKET_TYPE_SOLD_OUT,
                "Not enough \"" + name + "\" tickets left. Please choose fewer tickets or a different ticket type.",
                data);
    }
}
