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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * An event's seating plan and its stock (TIC-6).
 *
 * <p>No remote call happens here: the caller reads the approved map
 * ({@link SeatingMapReader}) and the event's ticket types (seat-service) first,
 * with no transaction open, and hands them in.
 *
 * <ul>
 *   <li><b>Save</b> checks the plan against the map, then writes it and opens
 *       its stock: a counter for each count block. Seats and units need no
 *       row until someone takes one ({@link SeatingClaim}).</li>
 *   <li><b>An event with active bookings can't get a plan</b> (409
 *       {@value #HAS_BOOKINGS}): those tickets were sold without a place on
 *       the map. Checked under the plan's lock. Booking creation does not
 *       take that lock yet, so a booking made in the same instant as a first
 *       save can slip past; TIC-36 closes that before plans are switched on.</li>
 *   <li><b>A plan changes only over the revision the caller read</b> (409
 *       {@value #PLAN_CHANGED}), and only while nothing is held, sold or kept
 *       off sale on it (409 {@value #PLAN_IN_USE}).</li>
 *   <li><b>Copy</b> puts a series template's plan on one of its dates, with
 *       the ticket types mapped (by name, {@link CategoryNameMapping}). It is
 *       safe to repeat: a date that already has a plan keeps it.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SeatingPlanService {

    public static final String HAS_BOOKINGS = "EVENT_HAS_BOOKINGS";
    public static final String PLAN_CHANGED = "PLAN_CHANGED";
    public static final String PLAN_IN_USE = "PLAN_IN_USE";
    public static final String TICKET_TYPES_DIFFER = "TICKET_TYPES_DIFFER";

    private final SeatingPlanRepository plans;
    private final SeatingPlanBlockRepository blocks;
    private final SeatingCountStockRepository countStock;
    private final SeatingClaimRepository claims;
    private final BookingRepository bookings;

    /** A plan with its blocks, in order. */
    public record PlanView(SeatingPlan plan, List<SeatingPlanBlock> blocks) { }

    public enum CopyOutcome { COPIED, ALREADY_HAS_PLAN, NO_TEMPLATE_PLAN }

    @Transactional(readOnly = true)
    public Optional<PlanView> find(UUID eventId) {
        return plans.findByEventId(eventId)
                .map(plan -> new PlanView(plan, blocks.findByPlanIdOrderByPosition(plan.getId())));
    }

    /**
     * Creates or replaces the event's plan.
     *
     * @param expectedRevision the revision the caller read; null for a first plan
     * @param map              the approved map the plan names, read before this call
     * @param eventCategories  the event's ticket types, read before this call
     */
    @Transactional
    public PlanView save(UUID eventId, Long expectedRevision, PlanRequest request, SeatingMap map,
                         Set<UUID> eventCategories, String actor) {
        CheckedPlan checked = SeatingPlanValidator.check(request, map, eventCategories);
        Optional<SeatingPlan> existing = plans.lockByEventId(eventId);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        SeatingPlan plan;
        if (existing.isEmpty()) {
            if (expectedRevision != null) {
                throw changed(null);
            }
            requireNoActiveBookings(eventId);
            plan = insert(SeatingPlan.builder()
                    .id(UUID.randomUUID())
                    .eventId(eventId)
                    .layoutVersionId(checked.layoutVersionId())
                    .revision(0)
                    .createdAt(now).createdBy(actor)
                    .updatedAt(now).updatedBy(actor)
                    .build());
        } else {
            plan = existing.get();
            if (expectedRevision == null || expectedRevision != plan.getRevision()) {
                throw changed(plan.getRevision());
            }
            requireNothingTaken(eventId);
            requireNoActiveBookings(eventId);
            countStock.deleteUntakenForEvent(eventId);
            blocks.deleteByPlanId(plan.getId());
            plan.setLayoutVersionId(checked.layoutVersionId());
            plan.setRevision(plan.getRevision() + 1);
            plan.setUpdatedAt(now);
            plan.setUpdatedBy(actor);
            plan = plans.saveAndFlush(plan);
        }
        List<SeatingPlanBlock> written = writeBlocks(plan, toBlocks(checked));
        log.info("Seating plan saved eventId={} planId={} revision={} blocks={}", eventId, plan.getId(),
                plan.getRevision(), written.size());
        return new PlanView(plan, written);
    }

    /**
     * Puts a series template's plan on one of its dates (TIC-6; the generator
     * calls it from TIC-36). {@code categoryMap} maps each template ticket type
     * to the date's ({@link CategoryNameMapping#byName}); a template block whose
     * type the date lacks refuses the copy (409 {@value #TICKET_TYPES_DIFFER})
     * and the date gets no plan.
     */
    @Transactional
    public CopyOutcome copyFromTemplate(UUID templateEventId, UUID dateEventId, Map<UUID, UUID> categoryMap,
                                        String actor) {
        Optional<SeatingPlan> template = plans.findByEventId(templateEventId);
        if (template.isEmpty()) {
            return CopyOutcome.NO_TEMPLATE_PLAN;
        }
        if (plans.lockByEventId(dateEventId).isPresent()) {
            return CopyOutcome.ALREADY_HAS_PLAN;
        }
        requireNoActiveBookings(dateEventId);
        List<SeatingPlanBlock> source = blocks.findByPlanIdOrderByPosition(template.get().getId());
        Map<UUID, UUID> mapping = categoryMap == null ? Map.of() : categoryMap;
        List<UUID> missing = source.stream().map(SeatingPlanBlock::getCategoryId)
                .filter(id -> mapping.get(id) == null).distinct().toList();
        if (!missing.isEmpty()) {
            throw new ApiProblemException(HttpStatus.CONFLICT, TICKET_TYPES_DIFFER,
                    "This date doesn't have every ticket type the series' seating plan sells.",
                    Map.of("missingCategoryIds", missing));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        SeatingPlan plan = insert(SeatingPlan.builder()
                .id(UUID.randomUUID())
                .eventId(dateEventId)
                .layoutVersionId(template.get().getLayoutVersionId())
                .revision(0)
                .copiedFromEventId(templateEventId)
                .createdAt(now).createdBy(actor)
                .updatedAt(now).updatedBy(actor)
                .build());
        List<SeatingPlanBlock> copies = new ArrayList<>();
        for (SeatingPlanBlock b : source) {
            copies.add(SeatingPlanBlock.builder()
                    .position(b.getPosition())
                    .categoryId(mapping.get(b.getCategoryId()))
                    .kind(b.getKind())
                    .sectionCode(b.getSectionCode())
                    .places(b.getPlaces())
                    .capacity(b.getCapacity())
                    .placeCount(b.getPlaceCount())
                    .build());
        }
        List<SeatingPlanBlock> written = writeBlocks(plan, copies);
        log.info("Seating plan copied templateEventId={} dateEventId={} blocks={}", templateEventId, dateEventId,
                written.size());
        return CopyOutcome.COPIED;
    }

    private SeatingPlan insert(SeatingPlan plan) {
        try {
            return plans.saveAndFlush(plan);
        } catch (DataIntegrityViolationException e) {
            // Someone else gave the event a plan in the same instant.
            throw changed(null);
        }
    }

    private List<SeatingPlanBlock> writeBlocks(SeatingPlan plan, List<SeatingPlanBlock> drafts) {
        List<SeatingPlanBlock> written = new ArrayList<>();
        for (SeatingPlanBlock draft : drafts) {
            written.add(SeatingPlanBlock.builder()
                    .id(UUID.randomUUID())
                    .planId(plan.getId())
                    .position(draft.getPosition())
                    .categoryId(draft.getCategoryId())
                    .kind(draft.getKind())
                    .sectionCode(draft.getSectionCode())
                    .places(draft.getPlaces())
                    .capacity(draft.getCapacity())
                    .placeCount(draft.getPlaceCount())
                    .build());
        }
        blocks.saveAllAndFlush(written);
        for (SeatingPlanBlock block : written) {
            if (block.isCountBlock()) {
                countStock.open(block.getId(), plan.getEventId(), block.getCapacity());
            }
        }
        return written;
    }

    private static List<SeatingPlanBlock> toBlocks(CheckedPlan checked) {
        List<SeatingPlanBlock> drafts = new ArrayList<>();
        for (CheckedPlan.Block b : checked.blocks()) {
            drafts.add(SeatingPlanBlock.builder()
                    .position(b.position())
                    .categoryId(b.categoryId())
                    .kind(b.kind())
                    .sectionCode(b.sectionCode())
                    .places(b.places())
                    .capacity(b.countBlock() ? b.capacity() : null)
                    .placeCount(b.placeCount())
                    .build());
        }
        return drafts;
    }

    private void requireNoActiveBookings(UUID eventId) {
        long active = bookings.countActiveByEvent(eventId);
        if (active > 0) {
            throw new ApiProblemException(HttpStatus.CONFLICT, HAS_BOOKINGS,
                    "This event already has bookings without a place on the map, so it can't get a seating plan.",
                    Map.of("activeBookings", active));
        }
    }

    private void requireNothingTaken(UUID eventId) {
        long taken = claims.countByEventId(eventId) + countStock.takenOnEvent(eventId);
        if (taken > 0) {
            throw new ApiProblemException(HttpStatus.CONFLICT, PLAN_IN_USE,
                    "Places on this seating plan are held, sold or kept off sale, so it can't be changed.",
                    Map.of("placesTaken", taken));
        }
    }

    private static ApiProblemException changed(Long revision) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("revision", revision);
        return new ApiProblemException(HttpStatus.CONFLICT, PLAN_CHANGED,
                "This seating plan was changed by someone else just now. Reload it and try again.", data);
    }
}
