package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.exception.DependencyUnavailableException;
import com.innbucks.bookingservice.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The public seat map and availability (TIC-41): only what a buyer may see, levels never counts. */
class SeatingPublicViewTest {

    private final SeatingPlanRepository plans = mock(SeatingPlanRepository.class);
    private final SeatingPlanBlockRepository blocks = mock(SeatingPlanBlockRepository.class);
    private final SeatingClaimRepository claims = mock(SeatingClaimRepository.class);
    private final SeatingCountStockRepository countStock = mock(SeatingCountStockRepository.class);
    private final EventServiceClient events = mock(EventServiceClient.class);
    private final SeatServiceClient seats = mock(SeatServiceClient.class);

    private final UUID eventId = UUID.randomUUID();
    private final UUID floor = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();
    private final UUID planId = UUID.randomUUID();
    private final UUID countBlock = UUID.randomUUID();
    private final UUID seatBlock = UUID.randomUUID();

    private SeatingPublicView view(boolean enabled) {
        return new SeatingPublicView(plans, blocks, claims, countStock, events, seats, "token", enabled);
    }

    private void sales(String status) {
        when(events.salesWindow(any(), any())).thenReturn(ApiResult.ok("ok",
                EventSalesWindowDTO.builder().eventId(eventId).status(status).build()));
    }

    @BeforeEach
    void aPublishedPlan() {
        sales(EventSalesWindowDTO.ON_SALE);
        when(plans.findByEventId(eventId)).thenReturn(Optional.of(SeatingPlan.builder().id(planId).eventId(eventId)
                .layoutVersionId(SeatingMaps.VERSION).status(SeatingPlanStatus.PUBLISHED).build()));
        when(blocks.findByPlanIdOrderByPosition(planId)).thenReturn(List.of(
                SeatingPlanBlock.builder().id(countBlock).planId(planId).position(0).categoryId(floor)
                        .kind(PlanBlockKind.SECTION).sectionCode("F").sellMode(SellMode.BY_COUNT).capacity(400)
                        .placeCount(400).build(),
                SeatingPlanBlock.builder().id(seatBlock).planId(planId).position(1).categoryId(general)
                        .kind(PlanBlockKind.ROWS).sectionCode("N1").places(List.of("A"))
                        .sellMode(SellMode.BY_SEAT).placeCount(9).build()));
        when(countStock.findByEventId(eventId)).thenReturn(List.of(SeatingCountStock.builder().blockId(countBlock)
                .eventId(eventId).capacity(400).sold(380).held(15).build()));
        when(claims.statesOnEvent(eventId)).thenReturn(List.of(
                new ClaimState(seatBlock, "N1:A:2", SeatingClaim.Status.SOLD),
                new ClaimState(seatBlock, "N1:A:1", SeatingClaim.Status.HELD),
                new ClaimState(seatBlock, "N1:A:9", SeatingClaim.Status.BLOCKED)));
        when(seats.categoriesForEvent(eventId)).thenReturn(ApiResult.ok(List.of(
                CategoryLookupDTO.builder().seatCategoryId(floor).name("Floor").currentPrice(new BigDecimal("25.00"))
                        .build(),
                CategoryLookupDTO.builder().seatCategoryId(general).name("General")
                        .currentPrice(new BigDecimal("100.00")).currentTierName("Early bird").build())));
    }

    @Test
    void levels_areNeverCounts() {
        assertThat(SeatingPublicView.level(0, 400)).isEqualTo(SeatingPublicView.Level.SOLD_OUT);
        assertThat(SeatingPublicView.level(10, 400)).isEqualTo(SeatingPublicView.Level.FEW_LEFT);
        assertThat(SeatingPublicView.level(40, 400)).isEqualTo(SeatingPublicView.Level.FEW_LEFT);
        assertThat(SeatingPublicView.level(41, 400)).isEqualTo(SeatingPublicView.Level.AVAILABLE);
        assertThat(SeatingPublicView.level(11, 20)).isEqualTo(SeatingPublicView.Level.AVAILABLE);
    }

    @Test
    void availability_givesALevelPerBlock_thePrice_andTheTakenSeats() {
        SeatingPublicView.Availability a = view(true).availability(eventId);

        assertThat(a.pollSeconds()).isEqualTo(SeatingPublicView.POLL_SECONDS);
        SeatingPublicView.BlockAvailability count = a.blocks().get(0);
        assertThat(count.level()).isEqualTo(SeatingPublicView.Level.FEW_LEFT);
        assertThat(count.currentPrice()).isEqualByComparingTo("25.00");
        assertThat(count.held()).as("a count block shows no seats and no count").isNull();
        SeatingPublicView.BlockAvailability seated = a.blocks().get(1);
        assertThat(seated.held()).containsExactly("N1:A:1");
        assertThat(seated.sold()).containsExactly("N1:A:2");
        assertThat(seated.unavailable()).containsExactly("N1:A:9");
        assertThat(seated.level()).isEqualTo(SeatingPublicView.Level.FEW_LEFT);
        assertThat(seated.priceTierName()).isEqualTo("Early bird");
    }

    @Test
    void anEventNotOnSale_orATypeSeatServiceNoLongerLists_isNotOnSale() {
        sales(EventSalesWindowDTO.SALES_PAUSED);
        assertThat(view(true).availability(eventId).blocks())
                .extracting(SeatingPublicView.BlockAvailability::level)
                .containsOnly(SeatingPublicView.Level.NOT_ON_SALE);

        sales(EventSalesWindowDTO.ON_SALE);
        when(seats.categoriesForEvent(eventId)).thenReturn(ApiResult.ok(List.of(
                CategoryLookupDTO.builder().seatCategoryId(floor).name("Floor").build())));
        assertThat(view(true).availability(eventId).blocks().get(1).level())
                .isEqualTo(SeatingPublicView.Level.NOT_ON_SALE);
    }

    @Test
    void seatServiceDown_stillAnswers_withoutPricesOrNames() {
        when(seats.categoriesForEvent(eventId)).thenThrow(new RuntimeException("down"));

        SeatingPublicView.Availability a = view(true).availability(eventId);
        assertThat(a.blocks()).extracting(SeatingPublicView.BlockAvailability::currentPrice).containsOnlyNulls();
        assertThat(a.blocks().get(1).level()).isEqualTo(SeatingPublicView.Level.FEW_LEFT);
        assertThat(view(true).plan(eventId).blocks())
                .extracting(SeatingPublicView.PublicBlock::ticketType).containsOnlyNulls();
    }

    @Test
    void thePlan_namesTheMapAndWhatSellsWhere() {
        SeatingPublicView.PublicPlan plan = view(true).plan(eventId);

        assertThat(plan.mapPath()).isEqualTo("/seating-layouts/approved/" + SeatingMaps.VERSION);
        assertThat(plan.blocks()).extracting(SeatingPublicView.PublicBlock::ticketType)
                .containsExactly("Floor", "General");
        assertThat(plan.blocks().get(0).places()).isNull();
        assertThat(plan.blocks().get(1).places()).containsExactly("A");
    }

    @Test
    void aDraftEvent_aDraftPlan_orSalesSwitchedOff_isThe404_andAnUnansweredEventIs503() {
        sales(EventSalesWindowDTO.NOT_PUBLISHED);
        assertThatThrownBy(() -> view(true).plan(eventId)).isInstanceOf(NotFoundException.class);
        verify(plans, never()).findByEventId(any());

        sales(EventSalesWindowDTO.ON_SALE);
        when(plans.findByEventId(eventId)).thenReturn(Optional.of(SeatingPlan.builder().id(planId).eventId(eventId)
                .layoutVersionId(SeatingMaps.VERSION).status(SeatingPlanStatus.DRAFT).build()));
        assertThatThrownBy(() -> view(true).availability(eventId)).isInstanceOf(NotFoundException.class);

        assertThatThrownBy(() -> view(false).plan(eventId)).isInstanceOf(NotFoundException.class);

        when(events.salesWindow(any(), any())).thenReturn(ApiResult.ok("fallback", null));
        assertThatThrownBy(() -> view(true).plan(eventId)).isInstanceOf(DependencyUnavailableException.class);
    }
}
