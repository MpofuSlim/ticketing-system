package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.repository.BookingRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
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

    {
        when(plans.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private PlanRequest request() {
        return new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(floor, PlanBlockKind.SECTION, "F", null, null, null, 400),
                new PlanRequest.Block(vip, PlanBlockKind.UNITS, "VIP", null, null, List.of("T1"), null)));
    }

    private SeatingPlan existing(long revision) {
        LocalDateTime now = LocalDateTime.now(java.time.ZoneOffset.UTC);
        return SeatingPlan.builder().id(UUID.randomUUID()).eventId(eventId).layoutVersionId(SeatingMaps.VERSION)
                .revision(revision).createdAt(now).updatedAt(now).build();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFirstPlan_writesItsBlocks_andOpensACounterForEachCountBlockOnly() {
        when(plans.lockByEventId(eventId)).thenReturn(Optional.empty());

        SeatingPlanService.PlanView view = service.save(eventId, null, request(), SeatingMaps.map(),
                Set.of(floor, vip), "organizer@example.com");

        assertThat(view.plan().getRevision()).isZero();
        assertThat(view.plan().getCreatedBy()).isEqualTo("organizer@example.com");
        ArgumentCaptor<List<SeatingPlanBlock>> written = ArgumentCaptor.forClass(List.class);
        verify(blocks).saveAllAndFlush(written.capture());
        assertThat(written.getValue()).extracting(SeatingPlanBlock::getKind)
                .containsExactly(PlanBlockKind.SECTION, PlanBlockKind.UNITS);
        assertThat(written.getValue().get(1).getPlaces()).containsExactly("T1");
        verify(countStock).open(written.getValue().get(0).getId(), eventId, 400);
        verify(countStock, never()).open(eq(written.getValue().get(1).getId()), any(), anyInt());
    }

    @Test
    void anEventWithActiveBookings_cantGetAPlan() {
        when(plans.lockByEventId(eventId)).thenReturn(Optional.empty());
        when(bookings.countActiveByEvent(eventId)).thenReturn(3L);

        assertThatThrownBy(() -> service.save(eventId, null, request(), SeatingMaps.map(), Set.of(floor, vip), "a"))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.HAS_BOOKINGS);
                    assertThat(e.getExtra()).containsEntry("activeBookings", 3L);
                });
        verify(plans, never()).saveAndFlush(any());
    }

    @Test
    void aChange_needsTheRevisionTheCallerRead() {
        when(plans.lockByEventId(eventId)).thenReturn(Optional.of(existing(4)));

        assertThatThrownBy(() -> service.save(eventId, 3L, request(), SeatingMaps.map(), Set.of(floor, vip), "a"))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_CHANGED);
                    assertThat(e.getExtra()).containsEntry("revision", 4L);
                });
        assertThatThrownBy(() -> service.save(eventId, null, request(), SeatingMaps.map(), Set.of(floor, vip), "a"))
                .isInstanceOf(ApiProblemException.class);

        when(plans.lockByEventId(eventId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.save(eventId, 0L, request(), SeatingMaps.map(), Set.of(floor, vip), "a"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_CHANGED));
    }

    @Test
    void aChange_replacesTheBlocks_andBumpsTheRevision_onlyWhileNothingIsTaken() {
        SeatingPlan plan = existing(4);
        when(plans.lockByEventId(eventId)).thenReturn(Optional.of(plan));

        SeatingPlanService.PlanView view = service.save(eventId, 4L, request(), SeatingMaps.map(),
                Set.of(floor, vip), "staff@innbucks.co.zw");

        assertThat(view.plan().getRevision()).isEqualTo(5);
        assertThat(view.plan().getUpdatedBy()).isEqualTo("staff@innbucks.co.zw");
        verify(countStock).deleteUntakenForEvent(eventId);
        verify(blocks).deleteByPlanId(plan.getId());

        when(claims.countByEventId(eventId)).thenReturn(1L);
        assertThatThrownBy(() -> service.save(eventId, 5L, request(), SeatingMaps.map(), Set.of(floor, vip), "a"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_IN_USE));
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

    @Test
    @SuppressWarnings("unchecked")
    void copy_mapsTheTicketTypes_andIsSafeToRepeat() {
        UUID template = UUID.randomUUID();
        UUID date = UUID.randomUUID();
        SeatingPlan templatePlan = existing(2);
        UUID dateFloor = UUID.randomUUID();
        UUID dateVip = UUID.randomUUID();
        when(plans.findByEventId(template)).thenReturn(Optional.of(templatePlan));
        when(plans.lockByEventId(date)).thenReturn(Optional.empty());
        when(blocks.findByPlanIdOrderByPosition(templatePlan.getId())).thenReturn(List.of(
                SeatingPlanBlock.builder().id(UUID.randomUUID()).planId(templatePlan.getId()).position(0)
                        .categoryId(floor).kind(PlanBlockKind.SECTION).sectionCode("F").capacity(400)
                        .placeCount(400).build(),
                SeatingPlanBlock.builder().id(UUID.randomUUID()).planId(templatePlan.getId()).position(1)
                        .categoryId(vip).kind(PlanBlockKind.UNITS).sectionCode("VIP").places(List.of("T1"))
                        .placeCount(1).build()));

        assertThat(service.copyFromTemplate(template, date, Map.of(floor, dateFloor, vip, dateVip), "series"))
                .isEqualTo(SeatingPlanService.CopyOutcome.COPIED);

        ArgumentCaptor<SeatingPlan> plan = ArgumentCaptor.forClass(SeatingPlan.class);
        verify(plans).saveAndFlush(plan.capture());
        assertThat(plan.getValue().getEventId()).isEqualTo(date);
        assertThat(plan.getValue().getCopiedFromEventId()).isEqualTo(template);
        assertThat(plan.getValue().getLayoutVersionId()).isEqualTo(SeatingMaps.VERSION);
        ArgumentCaptor<List<SeatingPlanBlock>> written = ArgumentCaptor.forClass(List.class);
        verify(blocks).saveAllAndFlush(written.capture());
        assertThat(written.getValue()).extracting(SeatingPlanBlock::getCategoryId).containsExactly(dateFloor, dateVip);
        verify(countStock).open(written.getValue().get(0).getId(), date, 400);

        when(plans.lockByEventId(date)).thenReturn(Optional.of(existing(0)));
        assertThat(service.copyFromTemplate(template, date, Map.of(), "series"))
                .isEqualTo(SeatingPlanService.CopyOutcome.ALREADY_HAS_PLAN);
        assertThat(service.copyFromTemplate(UUID.randomUUID(), date, Map.of(), "series"))
                .isEqualTo(SeatingPlanService.CopyOutcome.NO_TEMPLATE_PLAN);
    }

    @Test
    void copy_isRefused_whenTheDateLacksATicketType() {
        UUID template = UUID.randomUUID();
        UUID date = UUID.randomUUID();
        SeatingPlan templatePlan = existing(0);
        when(plans.findByEventId(template)).thenReturn(Optional.of(templatePlan));
        when(plans.lockByEventId(date)).thenReturn(Optional.empty());
        when(blocks.findByPlanIdOrderByPosition(templatePlan.getId())).thenReturn(List.of(
                SeatingPlanBlock.builder().id(UUID.randomUUID()).position(0).categoryId(vip)
                        .kind(PlanBlockKind.SECTION).sectionCode("VIP").placeCount(2).build()));

        assertThatThrownBy(() -> service.copyFromTemplate(template, date, Map.of(), "series"))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.TICKET_TYPES_DIFFER);
                    assertThat(e.getExtra()).containsEntry("missingCategoryIds", List.of(vip));
                });
        verify(plans, never()).saveAndFlush(any());
    }
}
