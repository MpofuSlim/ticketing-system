package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.NotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Keeping single seats off sale (TIC-7): a seat or unit of a block sold by
 * seat becomes a BLOCKED claim, which every sale already treats as taken and
 * the public availability shows as unavailable. Works on a draft or a
 * published plan, with sales or without; the plan and its revision never
 * change. Every hold and release is recorded ({@link SeatHoldEvent}).
 *
 * <p>The map is read before the transaction ({@link SeatingMapReader} refuses
 * an open one). The write takes the locks a sale takes, in the same order: the
 * event's seating lock (shared), then the ticket types' locks, ascending. So a
 * hold and a booking of one seat queue, and the one that comes second sees the
 * other's claim; {@code uq_seating_claims_place} is the backstop.
 */
@Service
@Slf4j
public class SeatHoldService {

    public static final String SEAT_NOT_ON_PLAN = "SEAT_NOT_ON_PLAN";
    public static final int MAX_SEATS = 500;
    public static final int MAX_REASON = 200;
    /** How much of a typed reason is read at all, so cleaning one costs the same whatever was sent. */
    private static final int MAX_RAW_REASON = 1000;
    static final int HISTORY_LIMIT = 200;
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\p{Cf}\\u2028\\u2029]");

    private final SeatingPlanRepository plans;
    private final SeatingPlanBlockRepository blocks;
    private final SeatingClaimRepository claims;
    private final SeatingCountStockRepository countStock;
    private final SeatHoldEventRepository events;
    private final SeatingMapReader maps;
    private final TransactionTemplate write;
    private final TransactionTemplate read;

    public SeatHoldService(SeatingPlanRepository plans, SeatingPlanBlockRepository blocks,
                           SeatingClaimRepository claims, SeatingCountStockRepository countStock,
                           SeatHoldEventRepository events, SeatingMapReader maps,
                           PlatformTransactionManager transactions) {
        this.plans = plans;
        this.blocks = blocks;
        this.claims = claims;
        this.countStock = countStock;
        this.events = events;
        this.maps = maps;
        this.write = new TransactionTemplate(transactions);
        this.read = new TransactionTemplate(transactions);
        this.read.setReadOnly(true);
    }

    /** A seat kept off sale. */
    public record HeldSeat(String seatKey, String sectionCode, UUID blockId, UUID categoryId, String reason,
                           String heldBy, LocalDateTime heldAt) { }

    /** What a hold did: the seats now kept off sale by it, and those that already were. */
    public record HoldOutcome(List<HeldSeat> held, List<String> alreadyHeld) { }

    /** What a release did: the seats back on sale, and those that were not kept off sale (left as they are). */
    public record ReleaseOutcome(List<String> released, List<String> notHeld) { }

    /** A count block's places kept off sale, beside what is sold and held and what a buyer can still get. */
    public record BlockHold(UUID blockId, String sectionCode, UUID categoryId, int capacity, int sold, int held,
                            int keptOffSale, int free, String reason, String heldBy, LocalDateTime heldAt) {

        static BlockHold of(SeatingCountStock s, SeatingPlanBlock b) {
            return new BlockHold(b.getId(), b.getSectionCode(), b.getCategoryId(), s.getCapacity(), s.getSold(),
                    s.getHeld(), s.getBlocked(), s.free(), s.getBlockedReason(), s.getBlockedBy(), s.getBlockedAt());
        }
    }

    public static final String BLOCK_NOT_FOUND = "BLOCK_NOT_FOUND";
    public static final String NOT_ENOUGH_PLACES = "NOT_ENOUGH_PLACES";

    /**
     * Sets how many of a count block's places are kept off sale (TIC-7, step 2):
     * an absolute number, so sending it twice changes nothing; 0 puts them all
     * back on sale. It must fit beside what is sold and held, else 409
     * {@value #NOT_ENOUGH_PLACES} with {@code data.mostYouCanKeep}. A reason is
     * required above 0.
     */
    public BlockHold setBlockHold(UUID eventId, UUID blockId, Integer places, String reason, String actor) {
        if (places == null || places < 0) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "PLACES_REQUIRED",
                    "Say how many places to keep off sale: 0 or more.");
        }
        String why = places > 0 ? cleanReason(reason, true) : cleanReason(reason, false);
        plans.findByEventId(eventId).orElseThrow(() -> new NotFoundException("Seating plan not found"));
        return write.execute(status -> {
            plans.lockEventShared(eventId);
            SeatingPlan plan = plans.findByEventId(eventId)
                    .orElseThrow(() -> new NotFoundException("Seating plan not found"));
            SeatingPlanBlock block = blocks.findById(blockId)
                    .filter(b -> b.getPlanId().equals(plan.getId()) && b.isCountBlock())
                    .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, BLOCK_NOT_FOUND,
                            "This plan has no block sold by count with that id."));
            lockTypes(List.of(block.getCategoryId()));
            SeatingCountStock before = countStock.findById(blockId)
                    .orElseThrow(() -> new IllegalStateException("Count block " + blockId + " has no stock"));
            if (before.getBlocked() == places && (places == 0 || java.util.Objects.equals(before.getBlockedReason(),
                    why))) {
                return BlockHold.of(before, block);
            }
            LocalDateTime at = LocalDateTime.now(ZoneOffset.UTC);
            int changed = countStock.setBlocked(blockId, places, places == 0 ? null : why,
                    places == 0 ? null : actor, places == 0 ? null : at);
            if (changed == 0) {
                int most = Math.max(0, before.getCapacity() - before.getSold() - before.getHeld());
                throw new ApiProblemException(HttpStatus.CONFLICT, NOT_ENOUGH_PLACES,
                        "Only " + most + " of section " + block.getSectionCode() + "'s places can be kept off sale: "
                                + "the rest are sold or held for buyers. Nothing was changed.",
                        Map.<String, Object>of("mostYouCanKeep", most, "places", places));
            }
            events.save(SeatHoldEvent.builder().id(UUID.randomUUID()).eventId(eventId)
                    .placeKey(block.getSectionCode()).blockId(blockId).action(SeatHoldEvent.Action.SET)
                    .places(places).reason(why).actor(actor).at(at).build());
            log.info("Count block places kept off sale eventId={} blockId={} from={} to={}", eventId, blockId,
                    before.getBlocked(), places);
            // Built from what was written: the entity in this transaction is the one read before the UPDATE.
            return new BlockHold(blockId, block.getSectionCode(), block.getCategoryId(), before.getCapacity(),
                    before.getSold(), before.getHeld(), places,
                    Math.max(0, before.getCapacity() - before.getSold() - before.getHeld() - places),
                    places == 0 ? null : why, places == 0 ? null : actor, places == 0 ? null : at);
        });
    }

    /** The count blocks with places kept off sale. */
    public List<BlockHold> heldBlocks(UUID eventId) {
        return read.execute(status -> {
            List<SeatingCountStock> stocks = countStock.findByEventId(eventId).stream()
                    .filter(s -> s.getBlocked() > 0).toList();
            Map<UUID, SeatingPlanBlock> byId = new HashMap<>();
            blocks.findAllById(stocks.stream().map(SeatingCountStock::getBlockId).toList())
                    .forEach(b -> byId.put(b.getId(), b));
            return stocks.stream().filter(s -> byId.containsKey(s.getBlockId()))
                    .map(s -> BlockHold.of(s, byId.get(s.getBlockId())))
                    .sorted(java.util.Comparator.comparing(BlockHold::sectionCode)).toList();
        });
    }

    /** Keeps seats off sale. All or nothing: any seat refused refuses the call. */
    public HoldOutcome hold(UUID eventId, List<String> seatKeys, String reason, String actor) {
        List<String> typed = typedKeys(seatKeys);
        String why = cleanReason(reason, true);
        SeatingPlan plan = plans.findByEventId(eventId)
                .orElseThrow(() -> new NotFoundException("Seating plan not found"));
        SeatingMap map = maps.approved(plan.getLayoutVersionId());
        return write.execute(status -> {
            plans.lockEventShared(eventId);
            SeatingPlan now = plans.findByEventId(eventId).orElse(null);
            if (now == null || !now.getId().equals(plan.getId())
                    || !now.getLayoutVersionId().equals(plan.getLayoutVersionId())) {
                throw new ApiProblemException(HttpStatus.CONFLICT, SeatingSale.PLAN_CHANGED,
                        "The seating plan changed just now. Reload it and try again.");
            }
            List<SeatingPlanBlock> planBlocks = blocks.findByPlanIdOrderByPosition(now.getId());
            Map<String, SeatingPlanBlock> blockOf = new LinkedHashMap<>();
            Map<String, String> problems = new LinkedHashMap<>();
            Map<String, SeatingPlanBlock> index = seatIndex(map, planBlocks, typed);
            for (String t : typed) {
                String key = SeatingSale.canonicalKey(map, t);
                SeatingPlanBlock block = key == null ? null : index.get(key);
                if (block == null) {
                    problems.put(t, "Seat " + t + " isn't sold by seat on this plan, so there's nothing to keep "
                            + "off sale.");
                } else {
                    blockOf.put(key, block);
                }
            }
            if (!problems.isEmpty()) {
                throw new ApiProblemException(HttpStatus.BAD_REQUEST, SEAT_NOT_ON_PLAN,
                        problems.size() == 1 ? problems.values().iterator().next()
                                : "Some of these seats aren't sold by seat on this plan.",
                        Map.<String, Object>of("seatKeys", problems));
            }
            lockTypes(blockOf.values().stream().map(SeatingPlanBlock::getCategoryId).toList());

            Map<String, SeatingClaim> existing = new HashMap<>();
            claims.findByEventIdAndPlaceKeyIn(eventId, blockOf.keySet()).forEach(c -> existing.put(c.getPlaceKey(), c));
            List<String> taken = existing.values().stream()
                    .filter(c -> c.getStatus() != SeatingClaim.Status.BLOCKED)
                    .map(SeatingClaim::getPlaceKey).sorted().toList();
            if (!taken.isEmpty()) {
                String which = taken.size() == 1 ? "Seat " + taken.get(0) + " is"
                        : "Seats " + String.join(", ", taken) + " are";
                throw new ApiProblemException(HttpStatus.CONFLICT, SeatingSale.SEAT_TAKEN,
                        which + " held for a buyer or sold, so can't be kept off sale. Nothing was changed.",
                        Map.<String, Object>of("seatKeys", taken));
            }
            LocalDateTime at = LocalDateTime.now(ZoneOffset.UTC);
            List<HeldSeat> held = new ArrayList<>();
            List<String> already = new ArrayList<>();
            List<SeatingClaim> rows = new ArrayList<>();
            for (Map.Entry<String, SeatingPlanBlock> e : blockOf.entrySet()) {
                if (existing.containsKey(e.getKey())) {
                    already.add(e.getKey());
                    continue;
                }
                SeatingPlanBlock block = e.getValue();
                rows.add(SeatingClaim.builder().id(UUID.randomUUID()).eventId(eventId).placeKey(e.getKey())
                        .blockId(block.getId()).status(SeatingClaim.Status.BLOCKED).holdReason(why).heldBy(actor)
                        .createdAt(at).updatedAt(at).build());
                events.save(SeatHoldEvent.builder().id(UUID.randomUUID()).eventId(eventId).placeKey(e.getKey())
                        .blockId(block.getId()).action(SeatHoldEvent.Action.HOLD).reason(why).actor(actor).at(at)
                        .build());
                held.add(new HeldSeat(e.getKey(), block.getSectionCode(), block.getId(), block.getCategoryId(), why,
                        actor, at));
            }
            claims.saveAllAndFlush(rows);
            log.info("Seats kept off sale eventId={} held={} alreadyHeld={}", eventId, held.size(), already.size());
            return new HoldOutcome(held, already);
        });
    }

    /** Puts kept-off-sale seats back on sale. A seat held for a buyer or sold is never touched. */
    public ReleaseOutcome release(UUID eventId, List<String> seatKeys, String reason, String actor) {
        List<String> typed = typedKeys(seatKeys);
        String why = cleanReason(reason, false);
        plans.findByEventId(eventId).orElseThrow(() -> new NotFoundException("Seating plan not found"));
        return write.execute(status -> {
            plans.lockEventShared(eventId);
            Map<String, SeatingClaim> blocked = new HashMap<>();
            for (SeatingClaim c : claims.findByEventIdAndStatusOrderByPlaceKey(eventId, SeatingClaim.Status.BLOCKED)) {
                blocked.put(c.getPlaceKey().toUpperCase(Locale.ROOT), c);
            }
            Map<String, SeatingClaim> toRelease = new LinkedHashMap<>();
            List<String> notHeld = new ArrayList<>();
            for (String t : typed) {
                SeatingClaim c = blocked.get(t.toUpperCase(Locale.ROOT));
                if (c == null) {
                    notHeld.add(t);
                } else {
                    toRelease.putIfAbsent(c.getPlaceKey(), c);
                }
            }
            if (!toRelease.isEmpty()) {
                Map<UUID, UUID> typeOfBlock = new HashMap<>();
                blocks.findAllById(toRelease.values().stream().map(SeatingClaim::getBlockId).distinct().toList())
                        .forEach(b -> typeOfBlock.put(b.getId(), b.getCategoryId()));
                lockTypes(typeOfBlock.values());
                LocalDateTime at = LocalDateTime.now(ZoneOffset.UTC);
                for (SeatingClaim c : toRelease.values()) {
                    events.save(SeatHoldEvent.builder().id(UUID.randomUUID()).eventId(eventId)
                            .placeKey(c.getPlaceKey()).blockId(c.getBlockId()).action(SeatHoldEvent.Action.RELEASE)
                            .reason(why).actor(actor).at(at).build());
                }
                claims.deleteAllInBatch(toRelease.values());
            }
            log.info("Seats back on sale eventId={} released={} notHeld={}", eventId, toRelease.size(),
                    notHeld.size());
            return new ReleaseOutcome(List.copyOf(toRelease.keySet()), notHeld);
        });
    }

    /** The seats kept off sale on the event, by place. */
    public List<HeldSeat> held(UUID eventId) {
        return read.execute(status -> {
            List<SeatingClaim> rows = claims.findByEventIdAndStatusOrderByPlaceKey(eventId,
                    SeatingClaim.Status.BLOCKED);
            Map<UUID, UUID> typeOfBlock = new HashMap<>();
            blocks.findAllById(rows.stream().map(SeatingClaim::getBlockId).distinct().toList())
                    .forEach(b -> typeOfBlock.put(b.getId(), b.getCategoryId()));
            return rows.stream().map(c -> new HeldSeat(c.getPlaceKey(), c.getPlaceKey().split(":", -1)[0],
                    c.getBlockId(), typeOfBlock.get(c.getBlockId()), c.getHoldReason(), c.getHeldBy(),
                    c.getCreatedAt())).toList();
        });
    }

    /** The most recent holds and releases on the event, newest first. */
    public List<SeatHoldEvent> history(UUID eventId) {
        return events.findByEventIdOrderByAtDesc(eventId, PageRequest.of(0, HISTORY_LIMIT));
    }

    // ---------------------------------------------------------------- helpers

    /** Each block sold by seat, by every seat or unit key it sells, for the sections named. */
    private static Map<String, SeatingPlanBlock> seatIndex(SeatingMap map, List<SeatingPlanBlock> planBlocks,
                                                           List<String> typed) {
        Set<String> sections = new LinkedHashSet<>();
        for (String t : typed) {
            sections.add(t.split(":", -1)[0].trim().toUpperCase(Locale.ROOT));
        }
        Map<String, SeatingPlanBlock> index = new HashMap<>();
        for (SeatingPlanBlock b : planBlocks) {
            if (b.isCountBlock() || !sections.contains(b.getSectionCode().toUpperCase(Locale.ROOT))) {
                continue;
            }
            for (List<String> run : SeatingSale.rows(map, b)) {
                for (String key : run) {
                    index.putIfAbsent(key, b);
                }
            }
        }
        return index;
    }

    private void lockTypes(Collection<UUID> types) {
        for (int key : new TreeSet<>(types.stream().map(SeatingSale::ticketTypeLockKey).toList())) {
            plans.lockTicketType(SeatingSale.TICKET_TYPE_LOCK_NAMESPACE, key);
        }
    }

    static List<String> typedKeys(List<String> seatKeys) {
        if (seatKeys == null || seatKeys.isEmpty()) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "SEAT_KEYS_REQUIRED",
                    "Name at least one seat, e.g. N1:A:12.");
        }
        if (seatKeys.size() > MAX_SEATS) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "TOO_MANY_SEATS",
                    "Name at most " + MAX_SEATS + " seats at a time.");
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String k : seatKeys) {
            String t = k == null ? "" : k.trim();
            if (t.isEmpty() || t.length() > 120) {
                throw new ApiProblemException(HttpStatus.BAD_REQUEST, "SEAT_KEYS_REQUIRED",
                        "Every seat needs its key, e.g. N1:A:12.");
            }
            if (seen.add(t.toUpperCase(Locale.ROOT))) {
                out.add(t);
            }
        }
        return out;
    }

    static String cleanReason(String reason, boolean required) {
        String raw = reason == null ? "" : reason.substring(0, Math.min(reason.length(), MAX_RAW_REASON));
        String r = CONTROL.matcher(raw).replaceAll(" ").replaceAll("<[^>]*>", "")
                .replaceAll("\\s+", " ").trim();
        if (r.isEmpty()) {
            if (required) {
                throw new ApiProblemException(HttpStatus.BAD_REQUEST, "REASON_REQUIRED",
                        "Say why these seats are kept off sale, e.g. Camera position.");
            }
            return null;
        }
        return r.length() > MAX_REASON ? r.substring(0, MAX_REASON) : r;
    }
}
