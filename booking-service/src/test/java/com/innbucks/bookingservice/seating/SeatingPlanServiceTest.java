package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.repository.BookingRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeatingPlanServiceTest {

    private final SeatingPlanRepository plans = mock(SeatingPlanRepository.class);
    private final SeatingPlanBlockRepository blocks = mock(SeatingPlanBlockRepository.class);
    private final SeatingCountStockRepository countStock = mock(SeatingCountStockRepository.class);
    private final SeatingClaimRepository claims = mock(SeatingClaimRepository.class);
    private final BookingRepository bookings = mock(BookingRepository.class);
    private final SeatingPlanService service = new SeatingPlanService(plans, blocks, countStock, claims, bookings);

    private final UUID eventId = UUID.randomUUID();
    private final UUID floor = UUID.randomUUID();
    private final UUID vip = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();
    private final Set<UUID> categories = Set.of(floor, vip, general);

    {
        when(plans.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private PlanRequest request() {
        return new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(floor, PlanBlockKind.SECTION, "F", null, null, null, 400),
                new PlanRequest.Block(vip, PlanBlockKind.UNITS, "VIP", null, null, List.of("T1"), null)));
    }

    private SeatingPlan existing(long revision) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        return SeatingPlan.builder().id(UUID.randomUUID()).eventId(eventId).layoutVersionId(SeatingMaps.VERSION)
                .revision(revision).createdAt(now).updatedAt(now).build();
    }

    private static SeatingPlanBlock countBlock(UUID planId, int position, UUID category, String section, int capacity) {
        return SeatingPlanBlock.builder().id(UUID.randomUUID()).planId(planId).position(position).categoryId(category)
                .kind(PlanBlockKind.SECTION).sellMode(SellMode.BY_COUNT).sectionCode(section).capacity(capacity)
                .placeCount(capacity).build();
    }

    private static SeatingPlanBlock unitsBlock(UUID planId, int position, UUID category, List<String> units) {
        return SeatingPlanBlock.builder().id(UUID.randomUUID()).planId(planId).position(position).categoryId(category)
                .kind(PlanBlockKind.UNITS).sellMode(SellMode.BY_SEAT).sectionCode("VIP").places(units)
                .placeCount(units.size()).build();
    }

    private static PlanRequest.Block keep(SeatingPlanBlock b, UUID category, PlanBlockKind kind, String section,
                                          List<String> units, Integer capacity) {
        return new PlanRequest.Block(b.getId(), category, kind, section, null, null, units, capacity, null);
    }

    private PlanView existingPlan(long revision, SeatingPlanBlock... current) {
        SeatingPlan plan = existing(revision);
        when(plans.lockByEventId(eventId)).thenReturn(Optional.of(plan));
        when(plans.findByEventId(eventId)).thenReturn(Optional.of(plan));
        when(blocks.findByPlanIdOrderByPosition(plan.getId())).thenReturn(List.of(current));
        return new PlanView(plan);
    }

    private record PlanView(SeatingPlan plan) { }

    @SuppressWarnings("unchecked")
    private static Map<String, String> problems(Throwable e) {
        assertThat(e).isInstanceOf(ApiProblemException.class);
        ApiProblemException problem = (ApiProblemException) e;
        assertThat(problem.getErrorCode()).isEqualTo(SeatingPlanValidator.INVALID);
        return (Map<String, String>) problem.getExtra().get("blocks");
    }

    // ------------------------------------------------------------ first plan

    @Test
    @SuppressWarnings("unchecked")
    void aFirstPlan_takesTheEventLock_writesItsBlocks_andOpensACounterForEachCountBlockOnly() {
        when(plans.lockByEventId(eventId)).thenReturn(Optional.empty());

        SeatingPlanService.PlanView view = service.save(eventId, null, request(), SeatingMaps.map(), categories,
                500, true, "organizer@example.com");

        assertThat(view.plan().getRevision()).isZero();
        assertThat(view.plan().isOwnEdits()).isTrue();
        InOrder order = inOrder(plans);
        order.verify(plans).lockEventExclusive(eventId);
        order.verify(plans).lockByEventId(eventId);
        ArgumentCaptor<List<SeatingPlanBlock>> written = ArgumentCaptor.forClass(List.class);
        verify(blocks).saveAllAndFlush(written.capture());
        assertThat(written.getValue()).extracting(SeatingPlanBlock::getSellMode)
                .containsExactly(SellMode.BY_COUNT, SellMode.BY_SEAT);
        verify(countStock).open(written.getValue().get(0).getId(), eventId, 400);
        verify(countStock, never()).open(eq(written.getValue().get(1).getId()), any(), anyInt());
    }

    @Test
    void anEventWithBookings_cantGetAPlan() {
        when(plans.lockByEventId(eventId)).thenReturn(Optional.empty());
        when(bookings.countActiveByEvent(eq(eventId), any())).thenReturn(3L);

        assertThatThrownBy(() -> service.save(eventId, null, request(), SeatingMaps.map(), categories, "a"))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.HAS_BOOKINGS);
                    assertThat(e.getExtra()).containsEntry("activeBookings", 3L);
                });
        verify(plans, never()).saveAndFlush(any());
    }

    @Test
    void aFirstPlan_cantKeepABlock_andMustFitTheEventsCapacity() {
        when(plans.lockByEventId(eventId)).thenReturn(Optional.empty());
        PlanRequest withId = new PlanRequest(SeatingMaps.VERSION, List.of(new PlanRequest.Block(UUID.randomUUID(),
                floor, PlanBlockKind.SECTION, "F", null, null, null, 400, null)));
        assertThat(problems(org.assertj.core.api.Assertions.catchThrowable(() ->
                service.save(eventId, null, withId, SeatingMaps.map(), categories, "a"))))
                .containsKey("blocks[0].id");

        assertThat(problems(org.assertj.core.api.Assertions.catchThrowable(() ->
                service.save(eventId, null, request(), SeatingMaps.map(), categories, 300, true, "a"))))
                .containsEntry("capacity", "The plan sells 401 places, more than the event's capacity of 300. "
                        + "Raise the event's capacity or sell fewer places.");
        verify(plans, never()).saveAndFlush(any());
    }

    @Test
    void aChange_needsTheRevisionTheCallerRead() {
        existingPlan(4);

        assertThatThrownBy(() -> service.save(eventId, 3L, request(), SeatingMaps.map(), categories, "a"))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_CHANGED);
                    assertThat(e.getExtra()).containsEntry("revision", 4L);
                });
        assertThatThrownBy(() -> service.save(eventId, null, request(), SeatingMaps.map(), categories, "a"))
                .isInstanceOf(ApiProblemException.class);

        when(plans.lockByEventId(eventId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.save(eventId, 0L, request(), SeatingMaps.map(), categories, "a"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_CHANGED));
    }

    // ------------------------------------------------------------ changing a plan

    @Test
    @SuppressWarnings("unchecked")
    void aChange_keepsNamedBlocksInPlace_removesTheRest_andAddsNewOnes() {
        SeatingPlan plan = existing(4);
        SeatingPlanBlock floorBlock = countBlock(plan.getId(), 0, floor, "F", 400);
        SeatingPlanBlock vipBlock = unitsBlock(plan.getId(), 1, vip, List.of("T1"));
        when(plans.lockByEventId(eventId)).thenReturn(Optional.of(plan));
        when(plans.findByEventId(eventId)).thenReturn(Optional.of(plan));
        when(blocks.findByPlanIdOrderByPosition(plan.getId())).thenReturn(List.of(floorBlock, vipBlock));
        PlanRequest change = new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(general, PlanBlockKind.ROWS, "N1", List.of("A"), null, null, null),
                keep(floorBlock, floor, PlanBlockKind.SECTION, "F", null, 250)));

        SeatingPlanService.PlanView view = service.save(eventId, 4L, change, SeatingMaps.map(), categories, 500,
                true, "staff@innbucks.co.zw");

        assertThat(view.plan().getRevision()).isEqualTo(5);
        assertThat(view.plan().isOwnEdits()).isTrue();
        assertThat(floorBlock.getPosition()).as("kept, moved to the end").isEqualTo(1);
        assertThat(floorBlock.getCapacity()).isEqualTo(250);
        verify(countStock).resize(floorBlock.getId(), 250);
        ArgumentCaptor<List<SeatingPlanBlock>> deleted = ArgumentCaptor.forClass(List.class);
        verify(blocks).deleteAll(deleted.capture());
        assertThat(deleted.getValue()).containsExactly(vipBlock);
        ArgumentCaptor<List<SeatingPlanBlock>> saved = ArgumentCaptor.forClass(List.class);
        verify(blocks, org.mockito.Mockito.times(2)).saveAllAndFlush(saved.capture());
        assertThat(saved.getAllValues().get(1)).singleElement().satisfies(added -> {
            assertThat(added.getCategoryId()).isEqualTo(general);
            assertThat(added.getPosition()).isZero();
            assertThat(added.getPlaces()).containsExactly("A");
        });
    }

    @Test
    void aBlockWithTakenPlaces_keepsItsTicketTypeSectionAndPlaces_andCantShrinkOrGo() {
        SeatingPlan plan = existing(1);
        SeatingPlanBlock floorBlock = countBlock(plan.getId(), 0, floor, "F", 400);
        SeatingPlanBlock vipBlock = unitsBlock(plan.getId(), 1, vip, List.of("T1", "T2"));
        when(plans.lockByEventId(eventId)).thenReturn(Optional.of(plan));
        when(blocks.findByPlanIdOrderByPosition(plan.getId())).thenReturn(List.of(floorBlock, vipBlock));
        when(countStock.findByEventId(eventId)).thenReturn(List.of(SeatingCountStock.builder()
                .blockId(floorBlock.getId()).eventId(eventId).capacity(400).sold(120).held(0).build()));
        when(claims.takenPlaces(eventId)).thenReturn(List.of(new TakenPlace(vipBlock.getId(), "VIP:T1")));

        PlanRequest shrink = new PlanRequest(SeatingMaps.VERSION, List.of(
                keep(floorBlock, floor, PlanBlockKind.SECTION, "F", null, 100),
                keep(vipBlock, vip, PlanBlockKind.UNITS, "VIP", List.of("T2"), null)));
        assertThat(problems(org.assertj.core.api.Assertions.catchThrowable(() ->
                service.save(eventId, 1L, shrink, SeatingMaps.map(), categories, "a"))))
                .containsEntry("blocks[0].capacity", "120 places are held, sold or kept off sale in this block, so "
                        + "it can't sell fewer than 120.")
                .containsEntry("blocks[1]", "1 place is held, sold or kept off sale in this block, so it must keep "
                        + "them. VIP:T1 is no longer in it.");

        PlanRequest retype = new PlanRequest(SeatingMaps.VERSION, List.of(
                keep(floorBlock, general, PlanBlockKind.SECTION, "F", null, 400)));
        assertThat(problems(org.assertj.core.api.Assertions.catchThrowable(() ->
                service.save(eventId, 1L, retype, SeatingMaps.map(), categories, "a"))))
                .containsEntry("blocks[0].categoryId", "120 places are held, sold or kept off sale in this block, "
                        + "so its ticket type can't change.")
                .containsEntry("removed[" + vipBlock.getId() + "]", "The block on section VIP has 1 place held, "
                        + "sold or kept off sale, so it can't be removed.");
        verify(blocks, never()).deleteAll(any());
        verify(plans, never()).saveAndFlush(any());

        PlanRequest grow = new PlanRequest(SeatingMaps.VERSION, List.of(
                keep(floorBlock, floor, PlanBlockKind.SECTION, "F", null, 450),
                keep(vipBlock, vip, PlanBlockKind.SECTION, "VIP", null, null)));
        assertThat(service.save(eventId, 1L, grow, SeatingMaps.map(), categories, "a").plan().getRevision())
                .isEqualTo(2);
        verify(countStock).resize(floorBlock.getId(), 450);
    }

    @Test
    void anUnknownBlockId_isRefused() {
        SeatingPlan plan = existing(0);
        when(plans.lockByEventId(eventId)).thenReturn(Optional.of(plan));
        when(blocks.findByPlanIdOrderByPosition(plan.getId())).thenReturn(List.of());
        PlanRequest stale = new PlanRequest(SeatingMaps.VERSION, List.of(new PlanRequest.Block(UUID.randomUUID(),
                floor, PlanBlockKind.SECTION, "F", null, null, null, 400, null)));

        assertThat(problems(org.assertj.core.api.Assertions.catchThrowable(() ->
                service.save(eventId, 0L, stale, SeatingMaps.map(), categories, "a"))))
                .containsEntry("blocks[0].id", "This plan has no block with this id. Leave the id out for a new block.");
    }

    @Test
    void aPlanThatDoesNotFitTheMap_writesNothing() {
        PlanRequest bad = new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(floor, PlanBlockKind.SECTION, "F", null, null, null, 900)));

        assertThatThrownBy(() -> service.save(eventId, null, bad, SeatingMaps.map(), Set.of(floor), "a"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanValidator.INVALID));
        verify(plans, never()).lockByEventId(any());
    }

    // ------------------------------------------------------------ bookings

    @Test
    void aCategoryBookingOnAPlanEvent_isRefused_underTheSharedLock() {
        when(plans.existsByEventId(eventId)).thenReturn(true);

        assertThatThrownBy(() -> service.requireNoPlanForBooking(eventId))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.SEATED_EVENT);
                    assertThat(e.getStatus().value()).isEqualTo(409);
                });
        InOrder order = inOrder(plans);
        order.verify(plans).lockEventShared(eventId);
        order.verify(plans).existsByEventId(eventId);

        UUID other = UUID.randomUUID();
        service.requireNoPlanForBooking(other);
        verify(plans).lockEventShared(other);
    }

    // ------------------------------------------------------------ series

    private SeatingPlan template(UUID templateId) {
        SeatingPlan templatePlan = existing(2);
        templatePlan.setLayoutVersionId(SeatingMaps.VERSION);
        when(plans.findByEventId(templateId)).thenReturn(Optional.of(templatePlan));
        when(blocks.findByPlanIdOrderByPosition(templatePlan.getId())).thenReturn(List.of(
                countBlock(templatePlan.getId(), 0, floor, "F", 400),
                unitsBlock(templatePlan.getId(), 1, vip, List.of("T1"))));
        return templatePlan;
    }

    @Test
    @SuppressWarnings("unchecked")
    void copy_mapsTheTicketTypes_andIsSafeToRepeat() {
        UUID templateId = UUID.randomUUID();
        UUID date = UUID.randomUUID();
        template(templateId);
        when(plans.lockByEventId(date)).thenReturn(Optional.empty());
        UUID dateFloor = UUID.randomUUID();
        UUID dateVip = UUID.randomUUID();

        assertThat(service.copyFromTemplate(templateId, date, Map.of(floor, dateFloor, vip, dateVip), "series"))
                .isEqualTo(SeatingPlanService.CopyOutcome.COPIED);

        verify(plans).lockEventExclusive(date);
        ArgumentCaptor<SeatingPlan> plan = ArgumentCaptor.forClass(SeatingPlan.class);
        verify(plans).saveAndFlush(plan.capture());
        assertThat(plan.getValue().getCopiedFromEventId()).isEqualTo(templateId);
        assertThat(plan.getValue().isOwnEdits()).isFalse();
        ArgumentCaptor<List<SeatingPlanBlock>> written = ArgumentCaptor.forClass(List.class);
        verify(blocks).saveAllAndFlush(written.capture());
        assertThat(written.getValue()).extracting(SeatingPlanBlock::getCategoryId).containsExactly(dateFloor, dateVip);
        assertThat(written.getValue()).extracting(SeatingPlanBlock::getSellMode)
                .containsExactly(SellMode.BY_COUNT, SellMode.BY_SEAT);
        verify(countStock).open(written.getValue().get(0).getId(), date, 400);

        when(plans.lockByEventId(date)).thenReturn(Optional.of(existing(0)));
        assertThat(service.copyFromTemplate(templateId, date, Map.of(), "series"))
                .isEqualTo(SeatingPlanService.CopyOutcome.ALREADY_HAS_PLAN);
        assertThat(service.copyFromTemplate(UUID.randomUUID(), date, Map.of(), "series"))
                .isEqualTo(SeatingPlanService.CopyOutcome.NO_TEMPLATE_PLAN);
    }

    @Test
    void copy_writesNothing_whenTheDateLacksATicketType() {
        UUID templateId = UUID.randomUUID();
        UUID date = UUID.randomUUID();
        template(templateId);
        when(plans.lockByEventId(date)).thenReturn(Optional.empty());

        assertThat(service.copyFromTemplate(templateId, date, Map.of(floor, UUID.randomUUID()), "series"))
                .isEqualTo(SeatingPlanService.CopyOutcome.TICKET_TYPES_DIFFER);
        verify(plans, never()).saveAndFlush(any());
    }

    @Test
    void apply_replacesAnUneditedCopy_andKeepsADateWithItsOwnChangesOrSales() {
        UUID templateId = UUID.randomUUID();
        template(templateId);
        Map<UUID, UUID> mapping = Map.of(floor, UUID.randomUUID(), vip, UUID.randomUUID());

        UUID edited = UUID.randomUUID();
        SeatingPlan own = existing(3);
        own.setOwnEdits(true);
        when(plans.lockByEventId(edited)).thenReturn(Optional.of(own));
        assertThat(service.applyTemplate(templateId, edited, mapping, "staff"))
                .isEqualTo(SeatingPlanService.CopyOutcome.KEPT_OWN);

        UUID sold = UUID.randomUUID();
        when(plans.lockByEventId(sold)).thenReturn(Optional.of(existing(0)));
        when(claims.takenPlaces(sold)).thenReturn(List.of(new TakenPlace(UUID.randomUUID(), "VIP:T1")));
        assertThat(service.applyTemplate(templateId, sold, mapping, "staff"))
                .isEqualTo(SeatingPlanService.CopyOutcome.KEPT_SOLD);

        UUID untouched = UUID.randomUUID();
        SeatingPlan copy = existing(0);
        when(plans.lockByEventId(untouched)).thenReturn(Optional.of(copy));
        SeatingPlanBlock oldCount = countBlock(copy.getId(), 0, UUID.randomUUID(), "F", 300);
        when(blocks.findByPlanIdOrderByPosition(copy.getId())).thenReturn(List.of(oldCount));
        assertThat(service.applyTemplate(templateId, untouched, mapping, "staff"))
                .isEqualTo(SeatingPlanService.CopyOutcome.UPDATED);
        assertThat(copy.getRevision()).isEqualTo(1);
        assertThat(copy.isOwnEdits()).isFalse();
        verify(countStock).deleteUntaken(oldCount.getId());
    }

    // ------------------------------------------------------------ publish (TIC-37)

    private Map<UUID, String> names(UUID... ids) {
        Map<UUID, String> byId = new java.util.LinkedHashMap<>();
        for (UUID id : ids) {
            byId.put(id, id.equals(floor) ? "Floor" : id.equals(vip) ? "VIP Tables" : "General");
        }
        return byId;
    }

    @Test
    void publish_aReadyPlan_isPublished_underTheEventLock() {
        PlanView p = existingPlan(2, countBlock(UUID.randomUUID(), 0, floor, "F", 400),
                unitsBlock(UUID.randomUUID(), 1, vip, List.of("T1")));

        SeatingPlanService.PlanView view = service.publish(eventId, names(floor, vip), 500, "organizer@example.com");

        assertThat(view.plan().getStatus()).isEqualTo(SeatingPlanStatus.PUBLISHED);
        assertThat(view.plan().getPublishedAt()).isNotNull();
        assertThat(view.plan().getPublishedBy()).isEqualTo("organizer@example.com");
        assertThat(view.plan().getRevision()).as("publishing is not an edit").isEqualTo(2);
        InOrder order = inOrder(plans);
        order.verify(plans).lockEventExclusive(eventId);
        order.verify(plans).lockByEventId(eventId);
        assertThat(p.plan().getStatus()).isEqualTo(SeatingPlanStatus.PUBLISHED);
    }

    @Test
    void publish_refuses_aTicketTypeWithNoPlaces_aGoneTicketType_andTooManyPlaces() {
        existingPlan(0, countBlock(UUID.randomUUID(), 0, floor, "F", 400),
                unitsBlock(UUID.randomUUID(), 1, vip, List.of("T1")));

        Map<String, String> problems = problems(org.assertj.core.api.Assertions.catchThrowable(
                () -> service.publish(eventId, names(floor, general), 300, "o")));

        assertThat(problems).containsKeys("blocks[1].categoryId", "categories[" + general + "]", "capacity");
        assertThat(problems.get("categories[" + general + "]")).startsWith("General has no places on the map");
        verify(plans, never()).saveAndFlush(any());
    }

    @Test
    void publishIfReady_answersPerDate_andLeavesANotReadyPlanADraft() {
        assertThat(service.publishIfReady(eventId, names(floor), "o"))
                .isEqualTo(SeatingPlanService.PublishOutcome.NO_PLAN);

        PlanView p = existingPlan(0, countBlock(UUID.randomUUID(), 0, floor, "F", 400));
        assertThat(service.publishIfReady(eventId, names(floor, vip), "o"))
                .isEqualTo(SeatingPlanService.PublishOutcome.NOT_READY);
        assertThat(p.plan().getStatus()).isEqualTo(SeatingPlanStatus.DRAFT);

        assertThat(service.publishIfReady(eventId, names(floor), "o"))
                .isEqualTo(SeatingPlanService.PublishOutcome.PUBLISHED);
        assertThat(service.publishIfReady(eventId, names(floor), "o"))
                .isEqualTo(SeatingPlanService.PublishOutcome.ALREADY_PUBLISHED);
    }

    @Test
    void unpublish_isRefusedWhilePlacesAreTaken_andAllowedOtherwise() {
        SeatingPlanBlock floorBlock = countBlock(UUID.randomUUID(), 0, floor, "F", 400);
        PlanView p = existingPlan(0, floorBlock);
        p.plan().setStatus(SeatingPlanStatus.PUBLISHED);
        p.plan().setPublishedAt(LocalDateTime.now(ZoneOffset.UTC));
        SeatingCountStock stock = SeatingCountStock.builder().blockId(floorBlock.getId()).eventId(eventId)
                .capacity(400).sold(3).held(1).build();
        when(countStock.findByEventId(eventId)).thenReturn(List.of(stock));

        assertThatThrownBy(() -> service.unpublish(eventId, "o"))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_IN_USE);
                    assertThat(e.getExtra()).containsEntry("placesTaken", 4L);
                });

        when(countStock.findByEventId(eventId)).thenReturn(List.of());
        assertThat(service.unpublish(eventId, "o").plan().getStatus()).isEqualTo(SeatingPlanStatus.DRAFT);
        assertThat(p.plan().getPublishedAt()).isNull();
    }

    @Test
    void savingAPublishedPlan_mustKeepEveryTicketTypePlaced() {
        PlanView p = existingPlan(1, countBlock(UUID.randomUUID(), 0, floor, "F", 400),
                unitsBlock(UUID.randomUUID(), 1, vip, List.of("T1")));
        p.plan().setStatus(SeatingPlanStatus.PUBLISHED);
        p.plan().setPublishedAt(LocalDateTime.now(ZoneOffset.UTC));
        PlanRequest floorOnly = new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(floor, PlanBlockKind.SECTION, "F", null, null, null, 400)));

        Map<String, String> problems = problems(org.assertj.core.api.Assertions.catchThrowable(
                () -> service.save(eventId, 1L, floorOnly, SeatingMaps.map(), Set.of(floor, vip), names(floor, vip),
                        500, true, "o")));

        assertThat(problems.get("categories[" + vip + "]")).startsWith("VIP Tables has no places on the map");
    }

    @Test
    void categorySeating_addsClaimsAndCountStock_capsTakenAtPlaces_andAsksNothingForNoIds() {
        when(blocks.placesByCategory(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(
                new CategoryCount(floor, 400L), new CategoryCount(vip, 2L), new CategoryCount(general, 9L)));
        when(blocks.claimsByCategory(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(
                new CategoryCount(vip, 3L), new CategoryCount(general, 2L)));
        when(blocks.countStockByCategory(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(
                new CategoryCount(floor, 35L), new CategoryCount(general, null)));

        assertThat(service.seatingByCategory(List.of(floor, vip, general, UUID.randomUUID())))
                .extracting(c -> c.categoryId() + ":" + c.places() + ":" + c.taken())
                .containsExactlyInAnyOrder(floor + ":400:35", vip + ":2:2", general + ":9:2");

        assertThat(service.seatingByCategory(List.of())).isEmpty();
        assertThat(service.seatingByCategory(null)).isEmpty();
        verify(blocks, org.mockito.Mockito.times(1)).placesByCategory(org.mockito.ArgumentMatchers.anyCollection());
    }

    // ------------------------------------------------------------ colours (TIC-133)

    private PlanRequest withColours(Map<UUID, String> colours) {
        return new PlanRequest(SeatingMaps.VERSION, request().blocks(), colours);
    }

    @Test
    void colours_mustBeHexForATicketTypeOnThePlan() {
        when(plans.lockByEventId(eventId)).thenReturn(Optional.empty());
        Map<UUID, String> colours = new java.util.LinkedHashMap<>();
        colours.put(floor, "blue");
        colours.put(general, "#3b82f6");

        assertThatThrownBy(() -> service.save(eventId, null, withColours(colours), SeatingMaps.map(), categories,
                500, true, "organizer@example.com"))
                .satisfies(e -> assertThat(problems(e))
                        .containsEntry("categoryColours." + floor, "Use a colour like #3b82f6.")
                        .containsEntry("categoryColours." + general, "This ticket type isn't sold on the plan."));
    }

    @Test
    void aFirstPlan_storesItsColours_inLowerCase() {
        when(plans.lockByEventId(eventId)).thenReturn(Optional.empty());

        SeatingPlanService.PlanView view = service.save(eventId, null,
                withColours(Map.of(floor, " #C9A227 ", vip, "#3b82f6")), SeatingMaps.map(), categories, 500, true,
                "organizer@example.com");

        assertThat(view.plan().getCategoryColours()).containsOnly(
                Map.entry(floor, "#c9a227"), Map.entry(vip, "#3b82f6"));
    }

    @Test
    void aChange_withoutColours_keepsThem_lessTicketTypesNoLongerOnThePlan_andEmptyClearsThem() {
        UUID planId = UUID.randomUUID();
        SeatingPlanBlock floorBlock = countBlock(planId, 0, floor, "F", 400);
        SeatingPlanBlock vipBlock = unitsBlock(planId, 1, vip, List.of("T1"));
        PlanView current = existingPlan(1, floorBlock, vipBlock);
        current.plan().setCategoryColours(Map.of(floor, "#c9a227", vip, "#3b82f6"));

        service.save(eventId, 1L, new PlanRequest(SeatingMaps.VERSION, List.of(
                keep(floorBlock, floor, PlanBlockKind.SECTION, "F", null, 400))), SeatingMaps.map(), categories,
                500, true, "organizer@example.com");
        assertThat(current.plan().getCategoryColours()).as("VIP left the plan, so its colour goes")
                .containsOnly(Map.entry(floor, "#c9a227"));

        service.save(eventId, 2L, new PlanRequest(SeatingMaps.VERSION, List.of(
                keep(floorBlock, floor, PlanBlockKind.SECTION, "F", null, 400)), Map.of()), SeatingMaps.map(),
                categories, 500, true, "organizer@example.com");
        assertThat(current.plan().getCategoryColours()).isEmpty();
    }

    @Test
    void aSeriesCopy_mapsTheTemplatesColoursToTheDatesTicketTypes() {
        UUID templateId = UUID.randomUUID();
        UUID date = UUID.randomUUID();
        template(templateId).setCategoryColours(Map.of(floor, "#c9a227", vip, "#3b82f6"));
        when(plans.lockByEventId(date)).thenReturn(Optional.empty());
        UUID dateFloor = UUID.randomUUID();
        UUID dateVip = UUID.randomUUID();

        service.copyFromTemplate(templateId, date, Map.of(floor, dateFloor, vip, dateVip), "series");

        ArgumentCaptor<SeatingPlan> plan = ArgumentCaptor.forClass(SeatingPlan.class);
        verify(plans).saveAndFlush(plan.capture());
        assertThat(plan.getValue().getCategoryColours()).containsOnly(
                Map.entry(dateFloor, "#c9a227"), Map.entry(dateVip, "#3b82f6"));
    }
}
