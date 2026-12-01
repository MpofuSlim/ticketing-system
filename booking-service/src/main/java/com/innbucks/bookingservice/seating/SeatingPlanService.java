package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.repository.BookingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * An event's seating plan and its stock (TIC-6, TIC-36).
 *
 * <p>No remote call happens here: the caller reads the approved map
 * ({@link SeatingMapReader}), the event and its ticket types first, with no
 * transaction open, and hands them in.
 *
 * <ul>
 *   <li><b>Every change takes the event's seating lock EXCLUSIVE first</b>
 *       ({@link SeatingPlanRepository#lockEventExclusive}); booking creation
 *       takes it SHARED ({@link #requireNoPlanForBooking}). So a booking and a
 *       first plan can never both pass their checks at once.</li>
 *   <li><b>An event with bookings can't get a plan</b> (409
 *       {@value #HAS_BOOKINGS}): those tickets were sold without a place on the
 *       map.</li>
 *   <li><b>A plan changes only over the revision the caller read</b> (409
 *       {@value #PLAN_CHANGED}). A block the request names by {@code id} is kept
 *       and updated in place, so its stock and claims stay with it; a block with
 *       places held, sold or kept off sale can't change ticket type, sell mode
 *       or section, drop a taken place, sell fewer than are taken, or be
 *       removed.</li>
 *   <li><b>Copy</b> puts a series template's plan on one of its dates, with the
 *       ticket types mapped (by name, {@link CategoryNameMapping}); <b>apply</b>
 *       does it again on a date whose plan nobody changed and nothing is taken
 *       on.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SeatingPlanService {

    public static final String HAS_BOOKINGS = "EVENT_HAS_BOOKINGS";
    public static final String PLAN_CHANGED = "PLAN_CHANGED";
    public static final String TICKET_TYPES_DIFFER = "TICKET_TYPES_DIFFER";
    public static final String SEATED_EVENT = "SEATED_EVENT";

    private final SeatingPlanRepository plans;
    private final SeatingPlanBlockRepository blocks;
    private final SeatingCountStockRepository countStock;
    private final SeatingClaimRepository claims;
    private final BookingRepository bookings;

    /** A plan with its blocks in order, and how many places each block has taken. */
    public record PlanView(SeatingPlan plan, List<SeatingPlanBlock> blocks, Map<UUID, Long> takenByBlock) {

        public PlanView(SeatingPlan plan, List<SeatingPlanBlock> blocks) {
            this(plan, blocks, Map.of());
        }

        public int totalPlaces() {
            return blocks.stream().mapToInt(SeatingPlanBlock::getPlaceCount).sum();
        }
    }

    public enum CopyOutcome {
        /** The date had no plan and now has the template's. */
        COPIED,
        /** The date's plan was the template's, unchanged, and now matches the template again. */
        UPDATED,
        /** Copy only: the date already has a plan, kept. */
        ALREADY_HAS_PLAN,
        /** Apply: someone changed the date's own plan, kept. */
        KEPT_OWN,
        /** Apply: places are held, sold or kept off sale on the date, kept. */
        KEPT_SOLD,
        /** The date lacks a ticket type the template's plan sells: nothing written. */
        TICKET_TYPES_DIFFER,
        /** The template has no plan: nothing to copy. */
        NO_TEMPLATE_PLAN
    }

    @Transactional(readOnly = true)
    public Optional<PlanView> find(UUID eventId) {
        return plans.findByEventId(eventId).map(plan -> view(plan, eventId));
    }

    /** How many places the event's plan sells; empty when it has none. */
    @Transactional(readOnly = true)
    public Optional<Integer> totalPlaces(UUID eventId) {
        return plans.findByEventId(eventId)
                .map(plan -> blocks.findByPlanIdOrderByPosition(plan.getId()).stream()
                        .mapToInt(SeatingPlanBlock::getPlaceCount).sum());
    }

    /**
     * Refuses a category booking on an event that sells by seating plan (409
     * {@value #SEATED_EVENT}). Called inside booking creation's transaction, so
     * the shared lock it takes holds until that booking commits.
     */
    public void requireNoPlanForBooking(UUID eventId) {
        plans.lockEventShared(eventId);
        if (plans.existsByEventId(eventId)) {
            throw new ApiProblemException(HttpStatus.CONFLICT, SEATED_EVENT,
                    "This event is sold by seat. Choose your seats to book.");
        }
    }

    /** As {@link #save(UUID, Long, PlanRequest, SeatingMap, Set, Integer, boolean, String)}, capacity unchecked. */
    @Transactional
    public PlanView save(UUID eventId, Long expectedRevision, PlanRequest request, SeatingMap map,
                         Set<UUID> eventCategories, String actor) {
        return save(eventId, expectedRevision, request, map, eventCategories, null, false, actor);
    }

    /**
     * Creates or changes the event's plan.
     *
     * @param expectedRevision the revision the caller read; null for a first plan
     * @param map              the approved map the plan names, read before this call
     * @param eventCategories  the event's ticket types, read before this call
     * @param eventCapacity    the event's total capacity, read before this call (null: not checked)
     * @param ownEdit          a person's change (marks a series date's plan as its own)
     */
    @Transactional
    public PlanView save(UUID eventId, Long expectedRevision, PlanRequest request, SeatingMap map,
                         Set<UUID> eventCategories, Integer eventCapacity, boolean ownEdit, String actor) {
        CheckedPlan checked = SeatingPlanValidator.check(request, map, eventCategories, eventCapacity);
        plans.lockEventExclusive(eventId);
        Optional<SeatingPlan> existing = plans.lockByEventId(eventId);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        if (existing.isEmpty()) {
            if (expectedRevision != null) {
                throw changed(null);
            }
            Map<String, String> problems = new LinkedHashMap<>();
            for (CheckedPlan.Block b : checked.blocks()) {
                if (b.id() != null) {
                    problems.put("blocks[" + b.position() + "].id", "This event has no plan yet, so no block "
                            + "can be kept. Leave the id out.");
                }
            }
            failIf(problems);
            requireNoActiveBookings(eventId, now);
            SeatingPlan plan = insert(SeatingPlan.builder()
                    .id(UUID.randomUUID())
                    .eventId(eventId)
                    .layoutVersionId(checked.layoutVersionId())
                    .revision(0)
                    .ownEdits(ownEdit)
                    .createdAt(now).createdBy(actor)
                    .updatedAt(now).updatedBy(actor)
                    .build());
            List<SeatingPlanBlock> written = writeNew(plan, toBlocks(checked.blocks()));
            log.info("Seating plan created eventId={} planId={} blocks={} places={}", eventId, plan.getId(),
                    written.size(), checked.totalPlaces());
            return new PlanView(plan, written, Map.of());
        }

        SeatingPlan plan = existing.get();
        if (expectedRevision == null || expectedRevision != plan.getRevision()) {
            throw changed(plan.getRevision());
        }
        List<SeatingPlanBlock> current = blocks.findByPlanIdOrderByPosition(plan.getId());
        Map<UUID, SeatingPlanBlock> byId = current.stream()
                .collect(Collectors.toMap(SeatingPlanBlock::getId, Function.identity()));
        Taken taken = taken(eventId);

        Map<String, String> problems = new LinkedHashMap<>();
        Set<UUID> kept = new HashSet<>();
        for (CheckedPlan.Block b : checked.blocks()) {
            if (b.id() == null) {
                continue;
            }
            SeatingPlanBlock old = byId.get(b.id());
            String path = "blocks[" + b.position() + "]";
            if (old == null) {
                problems.put(path + ".id", "This plan has no block with this id. Leave the id out for a new block.");
                continue;
            }
            kept.add(old.getId());
            long takenHere = taken.count(old.getId());
            if (takenHere == 0) {
                continue;
            }
            String why = takenHere + " place" + (takenHere == 1 ? " is" : "s are") + " held, sold or kept off sale "
                    + "in this block, so ";
            if (!old.getCategoryId().equals(b.categoryId())) {
                problems.put(path + ".categoryId", why + "its ticket type can't change.");
            } else if (old.getSellMode() != b.sellMode()) {
                problems.put(path + ".sellMode", why + "it can't change how it sells.");
            } else if (!old.getSectionCode().equals(b.sectionCode())) {
                problems.put(path + ".sectionCode", why + "it can't move to another section.");
            } else if (b.countBlock() && b.capacity() < takenHere) {
                problems.put(path + ".capacity", why + "it can't sell fewer than " + takenHere + ".");
            } else if (!b.countBlock()) {
                for (String place : taken.places(old.getId())) {
                    if (!SeatingPlanValidator.covers(map, b, place)) {
                        problems.put(path, why + "it must keep them. " + place + " is no longer in it.");
                        break;
                    }
                }
            }
        }
        List<SeatingPlanBlock> removed = current.stream().filter(b -> !kept.contains(b.getId())).toList();
        for (SeatingPlanBlock gone : removed) {
            long takenHere = taken.count(gone.getId());
            if (takenHere > 0) {
                problems.put("removed[" + gone.getId() + "]", "The block on section " + gone.getSectionCode()
                        + " has " + takenHere + " place" + (takenHere == 1 ? "" : "s")
                        + " held, sold or kept off sale, so it can't be removed.");
            }
        }
        failIf(problems);

        for (SeatingPlanBlock gone : removed) {
            if (gone.isCountBlock()) {
                countStock.deleteUntaken(gone.getId());
            }
        }
        blocks.deleteAll(removed);
        blocks.flush();
        List<SeatingPlanBlock> added = new ArrayList<>();
        for (CheckedPlan.Block b : checked.blocks()) {
            if (b.id() == null) {
                added.add(toBlock(b));
                continue;
            }
            SeatingPlanBlock block = byId.get(b.id());
            boolean wasCount = block.isCountBlock();
            block.setPosition(b.position());
            block.setCategoryId(b.categoryId());
            block.setKind(b.kind());
            block.setSellMode(b.sellMode());
            block.setSectionCode(b.sectionCode());
            block.setPlaces(b.places());
            block.setCapacity(b.countBlock() ? b.capacity() : null);
            block.setPlaceCount(b.placeCount());
            if (wasCount && b.countBlock()) {
                countStock.resize(block.getId(), b.capacity());
            } else if (wasCount) {
                countStock.deleteUntaken(block.getId());
            } else if (b.countBlock()) {
                countStock.open(block.getId(), eventId, b.capacity());
            }
        }
        blocks.saveAllAndFlush(byId.values().stream().filter(b -> kept.contains(b.getId())).toList());
        writeNew(plan, added);

        plan.setLayoutVersionId(checked.layoutVersionId());
        plan.setRevision(plan.getRevision() + 1);
        plan.setOwnEdits(plan.isOwnEdits() || ownEdit);
        plan.setUpdatedAt(now);
        plan.setUpdatedBy(actor);
        plan = plans.saveAndFlush(plan);
        log.info("Seating plan changed eventId={} planId={} revision={} kept={} added={} removed={} places={}",
                eventId, plan.getId(), plan.getRevision(), kept.size(), added.size(), removed.size(),
                checked.totalPlaces());
        return view(plan, eventId);
    }

    /**
     * Puts a series template's plan on a new date (the generator, TIC-36). Safe
     * to repeat: a date that already has a plan keeps it.
     * {@code categoryMap} maps each template ticket type to the date's.
     */
    @Transactional
    public CopyOutcome copyFromTemplate(UUID templateEventId, UUID dateEventId, Map<UUID, UUID> categoryMap,
                                        String actor) {
        return copyOnto(templateEventId, dateEventId, categoryMap, actor, false);
    }

    /**
     * Puts a series template's plan on one of its dates again ("apply to
     * dates", TIC-36): a date with no plan gets it, a date whose plan is the
     * template's unchanged copy and has nothing taken gets the new one, and any
     * other date keeps its own ({@code KEPT_OWN} / {@code KEPT_SOLD}).
     */
    @Transactional
    public CopyOutcome applyTemplate(UUID templateEventId, UUID dateEventId, Map<UUID, UUID> categoryMap,
                                     String actor) {
        return copyOnto(templateEventId, dateEventId, categoryMap, actor, true);
    }

    private CopyOutcome copyOnto(UUID templateEventId, UUID dateEventId, Map<UUID, UUID> categoryMap, String actor,
                                 boolean replaceUnedited) {
        Optional<SeatingPlan> template = plans.findByEventId(templateEventId);
        if (template.isEmpty()) {
            return CopyOutcome.NO_TEMPLATE_PLAN;
        }
        plans.lockEventExclusive(dateEventId);
        Optional<SeatingPlan> existing = plans.lockByEventId(dateEventId);
        if (existing.isPresent() && !replaceUnedited) {
            return CopyOutcome.ALREADY_HAS_PLAN;
        }
        if (existing.isPresent() && existing.get().isOwnEdits()) {
            return CopyOutcome.KEPT_OWN;
        }
        if (existing.isPresent() && taken(dateEventId).total() > 0) {
            return CopyOutcome.KEPT_SOLD;
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (existing.isEmpty()) {
            requireNoActiveBookings(dateEventId, now);
        }
        List<SeatingPlanBlock> source = blocks.findByPlanIdOrderByPosition(template.get().getId());
        Map<UUID, UUID> mapping = categoryMap == null ? Map.of() : categoryMap;
        List<UUID> missing = source.stream().map(SeatingPlanBlock::getCategoryId)
                .filter(id -> mapping.get(id) == null).distinct().toList();
        if (!missing.isEmpty()) {
            log.warn("Seating plan not copied, the date lacks ticket types templateEventId={} dateEventId={} "
                    + "missing={}", templateEventId, dateEventId, missing.size());
            return CopyOutcome.TICKET_TYPES_DIFFER;
        }
        List<SeatingPlanBlock> copies = new ArrayList<>();
        for (SeatingPlanBlock b : source) {
            copies.add(SeatingPlanBlock.builder()
                    .position(b.getPosition())
                    .categoryId(mapping.get(b.getCategoryId()))
                    .kind(b.getKind())
                    .sellMode(b.getSellMode())
                    .sectionCode(b.getSectionCode())
                    .places(b.getPlaces())
                    .capacity(b.getCapacity())
                    .placeCount(b.getPlaceCount())
                    .build());
        }
        SeatingPlan plan;
        CopyOutcome outcome;
        if (existing.isEmpty()) {
            plan = insert(SeatingPlan.builder()
                    .id(UUID.randomUUID())
                    .eventId(dateEventId)
                    .layoutVersionId(template.get().getLayoutVersionId())
                    .revision(0)
                    .copiedFromEventId(templateEventId)
                    .createdAt(now).createdBy(actor)
                    .updatedAt(now).updatedBy(actor)
                    .build());
            outcome = CopyOutcome.COPIED;
        } else {
            plan = existing.get();
            List<SeatingPlanBlock> old = blocks.findByPlanIdOrderByPosition(plan.getId());
            for (SeatingPlanBlock b : old) {
                if (b.isCountBlock()) {
                    countStock.deleteUntaken(b.getId());
                }
            }
            blocks.deleteAll(old);
            blocks.flush();
            plan.setLayoutVersionId(template.get().getLayoutVersionId());
            plan.setCopiedFromEventId(templateEventId);
            plan.setRevision(plan.getRevision() + 1);
            plan.setUpdatedAt(now);
            plan.setUpdatedBy(actor);
            plan = plans.saveAndFlush(plan);
            outcome = CopyOutcome.UPDATED;
        }
        List<SeatingPlanBlock> written = writeNew(plan, copies);
        log.info("Seating plan copied templateEventId={} dateEventId={} outcome={} blocks={}", templateEventId,
                dateEventId, outcome, written.size());
        return outcome;
    }

    private PlanView view(SeatingPlan plan, UUID eventId) {
        List<SeatingPlanBlock> found = new ArrayList<>(blocks.findByPlanIdOrderByPosition(plan.getId()));
        found.sort(Comparator.comparingInt(SeatingPlanBlock::getPosition));
        Taken taken = taken(eventId);
        Map<UUID, Long> byBlock = new LinkedHashMap<>();
        for (SeatingPlanBlock b : found) {
            byBlock.put(b.getId(), taken.count(b.getId()));
        }
        return new PlanView(plan, List.copyOf(found), byBlock);
    }

    /** Places taken on the event: claims (seats, units) and count stock sold + held, by block. */
    private record Taken(Map<UUID, List<String>> placesByBlock, Map<UUID, Long> countByBlock) {

        long count(UUID blockId) {
            return placesByBlock.getOrDefault(blockId, List.of()).size() + countByBlock.getOrDefault(blockId, 0L);
        }

        List<String> places(UUID blockId) {
            return placesByBlock.getOrDefault(blockId, List.of());
        }

        long total() {
            return placesByBlock.values().stream().mapToLong(List::size).sum()
                    + countByBlock.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    private Taken taken(UUID eventId) {
        Map<UUID, List<String>> places = new HashMap<>();
        for (TakenPlace claim : claims.takenPlaces(eventId)) {
            places.computeIfAbsent(claim.blockId(), id -> new ArrayList<>()).add(claim.placeKey());
        }
        Map<UUID, Long> counts = new HashMap<>();
        for (SeatingCountStock stock : countStock.findByEventId(eventId)) {
            counts.put(stock.getBlockId(), (long) stock.getSold() + stock.getHeld());
        }
        return new Taken(places, counts);
    }

    private SeatingPlan insert(SeatingPlan plan) {
        try {
            return plans.saveAndFlush(plan);
        } catch (DataIntegrityViolationException e) {
            // Someone else gave the event a plan in the same instant.
            throw changed(null);
        }
    }

    private List<SeatingPlanBlock> writeNew(SeatingPlan plan, List<SeatingPlanBlock> drafts) {
        List<SeatingPlanBlock> written = new ArrayList<>();
        for (SeatingPlanBlock draft : drafts) {
            written.add(SeatingPlanBlock.builder()
                    .id(UUID.randomUUID())
                    .planId(plan.getId())
                    .position(draft.getPosition())
                    .categoryId(draft.getCategoryId())
                    .kind(draft.getKind())
                    .sellMode(draft.getSellMode())
                    .sectionCode(draft.getSectionCode())
                    .places(draft.getPlaces())
                    .capacity(draft.getCapacity())
                    .placeCount(draft.getPlaceCount())
                    .build());
        }
        if (written.isEmpty()) {
            return written;
        }
        blocks.saveAllAndFlush(written);
        for (SeatingPlanBlock block : written) {
            if (block.isCountBlock()) {
                countStock.open(block.getId(), plan.getEventId(), block.getCapacity());
            }
        }
        return written;
    }

    private static SeatingPlanBlock toBlock(CheckedPlan.Block b) {
        return SeatingPlanBlock.builder()
                .position(b.position())
                .categoryId(b.categoryId())
                .kind(b.kind())
                .sellMode(b.sellMode())
                .sectionCode(b.sectionCode())
                .places(b.places())
                .capacity(b.countBlock() ? b.capacity() : null)
                .placeCount(b.placeCount())
                .build();
    }

    private static List<SeatingPlanBlock> toBlocks(List<CheckedPlan.Block> checked) {
        return checked.stream().map(SeatingPlanService::toBlock).toList();
    }

    private void requireNoActiveBookings(UUID eventId, LocalDateTime now) {
        long active = bookings.countActiveByEvent(eventId, now);
        if (active > 0) {
            throw new ApiProblemException(HttpStatus.CONFLICT, HAS_BOOKINGS,
                    "This event already has bookings without a place on the map, so it can't get a seating plan.",
                    Map.of("activeBookings", active));
        }
    }

    private static void failIf(Map<String, String> problems) {
        if (!problems.isEmpty()) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, SeatingPlanValidator.INVALID,
                    "The seating plan doesn't fit the map.", Map.of("blocks", problems));
        }
    }

    private static ApiProblemException changed(Long revision) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("revision", revision);
        return new ApiProblemException(HttpStatus.CONFLICT, PLAN_CHANGED,
                "This seating plan was changed by someone else just now. Reload it and try again.", data);
    }
}
