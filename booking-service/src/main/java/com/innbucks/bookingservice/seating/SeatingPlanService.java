package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.NotFoundException;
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
    /** Places are taken on a published plan, so it can't go back to a draft (TIC-37). */
    public static final String PLAN_IN_USE = "PLAN_IN_USE";
    static final String NOT_READY_MESSAGE = "The seating plan isn't ready to publish.";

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

    /** How publishing a series date's plan went (TIC-37). */
    public enum PublishOutcome {
        /** Published now. */
        PUBLISHED,
        /** It already was. */
        ALREADY_PUBLISHED,
        /** The date has no plan (yet): nothing to publish. */
        NO_PLAN,
        /** The plan doesn't pass the publish checks (a ticket type with no places, say): left a draft. */
        NOT_READY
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
     * For each ticket type a seating plan sells: its places, and how many are
     * taken (seats and units held, sold or kept off sale, plus count places
     * sold or held). A ticket type no plan sells is absent. seat-service reads
     * it so its category counts follow the plan (TIC-38).
     */
    @Transactional(readOnly = true)
    public List<SeatingPlanDtos.CategorySeating> seatingByCategory(java.util.Collection<UUID> categoryIds) {
        Set<UUID> ids = categoryIds == null ? Set.of() : categoryIds.stream()
                .filter(java.util.Objects::nonNull).collect(Collectors.toCollection(HashSet::new));
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<UUID, Long> taken = new HashMap<>();
        blocks.claimsByCategory(ids).forEach(c -> taken.merge(c.categoryId(), c.value(), Long::sum));
        blocks.countStockByCategory(ids).forEach(c -> taken.merge(c.categoryId(), c.value(), Long::sum));
        return blocks.placesByCategory(ids).stream()
                .map(p -> new SeatingPlanDtos.CategorySeating(p.categoryId(), p.value(),
                        Math.min(p.value(), taken.getOrDefault(p.categoryId(), 0L))))
                .sorted(Comparator.comparing(SeatingPlanDtos.CategorySeating::categoryId))
                .toList();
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
        return save(eventId, expectedRevision, request, map, eventCategories, null, eventCapacity, ownEdit, actor);
    }

    /**
     * As above, with the ticket types' names, for the message when a change
     * would leave a PUBLISHED plan with a ticket type nobody can buy (TIC-37).
     */
    @Transactional
    public PlanView save(UUID eventId, Long expectedRevision, PlanRequest request, SeatingMap map,
                         Set<UUID> eventCategories, Map<UUID, String> categoryNames, Integer eventCapacity,
                         boolean ownEdit, String actor) {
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
                    .categoryColours(checked.categoryColours() == null ? Map.of() : checked.categoryColours())
                    .features(checked.features() == null ? List.of() : checked.features())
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
        if (plan.getStatus() == SeatingPlanStatus.PUBLISHED) {
            // A published plan keeps every ticket type buyable (TIC-37).
            failIf(unplaced(eventCategories, categoryNames, checked.placesByCategory().keySet()),
                    "A published seating plan must give every ticket type places.");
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
            block.setZoneName(b.zoneName());
            block.setZoneShape(b.zoneShape());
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
        // Colours sent replace the plan's; none sent keeps them, less any ticket type the plan no longer sells.
        plan.setCategoryColours(keepSold(checked.categoryColours() != null ? checked.categoryColours()
                : plan.getCategoryColours(), checked.placesByCategory().keySet()));
        // Features sent replace the plan's (TIC-141); none sent keeps them.
        if (checked.features() != null) {
            plan.setFeatures(checked.features());
        }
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
     * Publishes the event's plan (TIC-37): from now on buyers see its map
     * (TIC-41) and book on it (TIC-40). Checked again first, against the
     * event's ticket types and capacity as they are now: every block's ticket
     * type still exists, every ticket type has places, and the plan sells no
     * more than the event holds (400 {@code SEATING_PLAN_INVALID}). Already
     * published = no change. Takes the event's seating lock, so it never
     * overlaps a save.
     *
     * @param eventCategories the event's ticket types by id with their names, read before this call
     * @param eventCapacity   the event's total capacity, read before this call (null: not checked)
     */
    @Transactional
    public PlanView publish(UUID eventId, Map<UUID, String> eventCategories, Integer eventCapacity, String actor) {
        plans.lockEventExclusive(eventId);
        SeatingPlan plan = plans.lockByEventId(eventId)
                .orElseThrow(() -> new NotFoundException("Seating plan not found"));
        List<SeatingPlanBlock> current = blocks.findByPlanIdOrderByPosition(plan.getId());
        failIf(readinessProblems(current, eventCategories, eventCapacity), NOT_READY_MESSAGE);
        if (plan.getStatus() != SeatingPlanStatus.PUBLISHED) {
            markPublished(plan, actor);
            plan = plans.saveAndFlush(plan);
            log.info("Seating plan published eventId={} planId={}", eventId, plan.getId());
        }
        return view(plan, eventId);
    }

    /**
     * {@link #publish} for one date of a series, answering how it went
     * instead of refusing: a date with no plan, or one that isn't ready, is
     * left as it is. Capacity is not checked here (each date's capacity is
     * not read); it was checked when the plan was saved or copied.
     */
    @Transactional
    public PublishOutcome publishIfReady(UUID eventId, Map<UUID, String> eventCategories, String actor) {
        plans.lockEventExclusive(eventId);
        Optional<SeatingPlan> found = plans.lockByEventId(eventId);
        if (found.isEmpty()) {
            return PublishOutcome.NO_PLAN;
        }
        SeatingPlan plan = found.get();
        if (plan.getStatus() == SeatingPlanStatus.PUBLISHED) {
            return PublishOutcome.ALREADY_PUBLISHED;
        }
        if (!readinessProblems(blocks.findByPlanIdOrderByPosition(plan.getId()), eventCategories, null)
                .isEmpty()) {
            return PublishOutcome.NOT_READY;
        }
        markPublished(plan, actor);
        plans.saveAndFlush(plan);
        log.info("Seating plan published with its series eventId={} planId={}", eventId, plan.getId());
        return PublishOutcome.PUBLISHED;
    }

    /**
     * Takes a published plan back to a draft (TIC-37), only while nothing is
     * held, sold or kept off sale on it (409 {@value #PLAN_IN_USE}): buyers
     * who hold places must keep seeing them. To stop selling for a while,
     * pause the EVENT's sales instead. A draft = no change.
     */
    @Transactional
    public PlanView unpublish(UUID eventId, String actor) {
        plans.lockEventExclusive(eventId);
        SeatingPlan plan = plans.lockByEventId(eventId)
                .orElseThrow(() -> new NotFoundException("Seating plan not found"));
        if (plan.getStatus() == SeatingPlanStatus.DRAFT) {
            return view(plan, eventId);
        }
        long taken = taken(eventId).total();
        if (taken > 0) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("placesTaken", taken);
            throw new ApiProblemException(HttpStatus.CONFLICT, PLAN_IN_USE, taken + " place"
                    + (taken == 1 ? " is" : "s are") + " held, sold or kept off sale on this plan, so it can't go "
                    + "back to a draft. Pause the event's ticket sales instead.", data);
        }
        plan.setStatus(SeatingPlanStatus.DRAFT);
        plan.setPublishedAt(null);
        plan.setPublishedBy(null);
        plan.setUpdatedAt(LocalDateTime.now(ZoneOffset.UTC));
        plan.setUpdatedBy(actor);
        plan = plans.saveAndFlush(plan);
        log.info("Seating plan back to draft eventId={} planId={}", eventId, plan.getId());
        return view(plan, eventId);
    }

    private static void markPublished(SeatingPlan plan, String actor) {
        plan.setStatus(SeatingPlanStatus.PUBLISHED);
        plan.setPublishedAt(LocalDateTime.now(ZoneOffset.UTC));
        plan.setPublishedBy(actor);
    }

    /** What stops a plan being published, keyed like the save's problems. Empty = ready. */
    static Map<String, String> readinessProblems(List<SeatingPlanBlock> planBlocks, Map<UUID, String> eventCategories,
                                                 Integer eventCapacity) {
        Map<String, String> problems = new LinkedHashMap<>();
        Map<UUID, String> categories = eventCategories == null ? Map.of() : eventCategories;
        if (planBlocks.isEmpty()) {
            problems.put("blocks", "The plan has no blocks, so it sells nothing.");
            return problems;
        }
        int total = 0;
        Set<UUID> placed = new HashSet<>();
        for (SeatingPlanBlock b : planBlocks) {
            total += b.getPlaceCount();
            placed.add(b.getCategoryId());
            if (!categories.containsKey(b.getCategoryId())) {
                problems.put("blocks[" + b.getPosition() + "].categoryId",
                        "This ticket type is no longer on the event. Change or remove the block.");
            }
        }
        problems.putAll(unplaced(categories.keySet(), categories, placed));
        if (eventCapacity != null && total > eventCapacity) {
            problems.put("capacity", "The plan sells " + total + " places but the event holds " + eventCapacity
                    + ". Raise the event's capacity or sell fewer places.");
        }
        return problems;
    }

    /** Every event ticket type that has no block, keyed {@code categories[<id>]}. */
    private static Map<String, String> unplaced(Set<UUID> eventCategories, Map<UUID, String> names,
                                                Set<UUID> placed) {
        Map<String, String> problems = new LinkedHashMap<>();
        if (eventCategories == null) {
            return problems;
        }
        for (UUID id : eventCategories) {
            if (!placed.contains(id)) {
                String name = names == null ? null : names.get(id);
                problems.put("categories[" + id + "]", (name == null || name.isBlank() ? "This ticket type" : name)
                        + " has no places on the map. Give it a block, or remove the ticket type.");
            }
        }
        return problems;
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
                    .zoneName(b.getZoneName())
                    .zoneShape(b.getZoneShape())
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
                    .categoryColours(mapColours(template.get().getCategoryColours(), mapping))
                    .features(template.get().getFeatures() == null ? List.of() : template.get().getFeatures())
                    .createdAt(now).createdBy(actor)
                    .updatedAt(now).updatedBy(actor)
                    .build());
            outcome = CopyOutcome.COPIED;
            if (template.get().getStatus() == SeatingPlanStatus.PUBLISHED) {
                // A date made from a published series sells on its map at once (TIC-37).
                markPublished(plan, actor);
                plan = plans.saveAndFlush(plan);
            }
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
            plan.setCategoryColours(mapColours(template.get().getCategoryColours(), mapping));
            plan.setFeatures(template.get().getFeatures() == null ? List.of() : template.get().getFeatures());
            if (template.get().getStatus() == SeatingPlanStatus.PUBLISHED
                    && plan.getStatus() != SeatingPlanStatus.PUBLISHED) {
                markPublished(plan, actor);
            }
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

    /** The colours of the ticket types still on the plan (TIC-133). */
    static Map<UUID, String> keepSold(Map<UUID, String> colours, Set<UUID> onPlan) {
        Map<UUID, String> out = new LinkedHashMap<>();
        if (colours != null) {
            colours.forEach((id, colour) -> {
                if (onPlan.contains(id)) {
                    out.put(id, colour);
                }
            });
        }
        return out;
    }

    /** A template's colours on a date, through the template-to-date ticket type map (TIC-133). */
    static Map<UUID, String> mapColours(Map<UUID, String> colours, Map<UUID, UUID> mapping) {
        Map<UUID, String> out = new LinkedHashMap<>();
        if (colours != null) {
            colours.forEach((id, colour) -> {
                UUID mapped = mapping.get(id);
                if (mapped != null) {
                    out.put(mapped, colour);
                }
            });
        }
        return out;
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
            counts.put(stock.getBlockId(), (long) stock.getSold() + stock.getHeld() + stock.getBlocked());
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
                    .zoneName(draft.getZoneName())
                    .zoneShape(draft.getZoneShape())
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
                .zoneName(b.zoneName())
                .zoneShape(b.zoneShape())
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
        failIf(problems, "The seating plan doesn't fit the map.");
    }

    private static void failIf(Map<String, String> problems, String message) {
        if (!problems.isEmpty()) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, SeatingPlanValidator.INVALID,
                    message, Map.of("blocks", problems));
        }
    }

    private static ApiProblemException changed(Long revision) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("revision", revision);
        return new ApiProblemException(HttpStatus.CONFLICT, PLAN_CHANGED,
                "This seating plan was changed by someone else just now. Reload it and try again.", data);
    }
}
