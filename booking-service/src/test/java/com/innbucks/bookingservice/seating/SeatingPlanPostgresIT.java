package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Seating plans and their stock (V38, TIC-6) against real Postgres: what a
 * save writes, the constraints that keep a place from being sold twice or a
 * count from going over, changing a plan, the active-bookings guard, and the
 * copy onto a series date.
 */
class SeatingPlanPostgresIT extends BookingStockPostgresTestBase {

    @Autowired private SeatingPlanService service;

    private final UUID eventId = UUID.randomUUID();
    private final UUID dateId = UUID.randomUUID();
    private final UUID floor = UUID.randomUUID();
    private final UUID vip = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();

    @AfterEach
    void cleanUp() {
        for (UUID event : List.of(eventId, dateId)) {
            jdbc.update("DELETE FROM seating_claims WHERE event_id = ?", event);
            jdbc.update("DELETE FROM seating_count_stock WHERE event_id = ?", event);
            jdbc.update("DELETE FROM seating_plans WHERE event_id = ?", event);
            jdbc.update("DELETE FROM bookings WHERE event_id = ?", event);
        }
    }

    private PlanRequest plan(int floorPlaces) {
        return new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(floor, PlanBlockKind.SECTION, "F", null, null, null, floorPlaces),
                new PlanRequest.Block(general, PlanBlockKind.ROWS, "N1", List.of("a"), null, null, null),
                new PlanRequest.Block(vip, PlanBlockKind.UNITS, "VIP", null, null, List.of("T1", "t2"), null)));
    }

    private SeatingPlanService.PlanView save(Long revision, PlanRequest request) {
        return service.save(eventId, revision, request, SeatingMaps.map(), Set.of(floor, vip, general),
                "organizer@example.com");
    }

    private void claim(UUID event, UUID blockId, String place) {
        jdbc.update("""
                INSERT INTO seating_claims (id, event_id, place_key, block_id, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'BLOCKED', now(), now())""", UUID.randomUUID(), event, place, blockId);
    }

    @Test
    void aSave_writesThePlan_itsBlocks_andACounterPerCountBlock() {
        SeatingPlanService.PlanView view = save(null, plan(400));

        assertThat(jdbc.queryForObject("SELECT revision FROM seating_plans WHERE event_id = ?", Long.class, eventId))
                .isZero();
        assertThat(jdbc.queryForList(
                "SELECT kind, section_code, places, capacity, place_count FROM seating_plan_blocks "
                        + "WHERE plan_id = ? ORDER BY position", view.plan().getId()))
                .extracting(r -> r.get("kind") + "|" + r.get("section_code") + "|" + r.get("places") + "|"
                        + r.get("capacity") + "|" + r.get("place_count"))
                .containsExactly("SECTION|F|null|400|400", "ROWS|N1|[\"A\"]|null|9", "UNITS|VIP|[\"T1\",\"T2\"]|null|2");
        assertThat(jdbc.queryForList("SELECT capacity, sold, held FROM seating_count_stock WHERE event_id = ?",
                eventId)).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("capacity", 400).containsEntry("sold", 0).containsEntry("held", 0));
        assertThat(service.find(eventId)).get().satisfies(found ->
                assertThat(found.blocks()).extracting(SeatingPlanBlock::getPlaces)
                        .containsExactly(null, List.of("A"), List.of("T1", "T2")));
    }

    @Test
    void aPlace_canBeClaimedOnce_andACountNeverGoesOver() {
        SeatingPlanService.PlanView view = save(null, plan(400));
        UUID rowsBlock = view.blocks().get(1).getId();
        UUID countBlock = view.blocks().get(0).getId();

        claim(eventId, rowsBlock, "N1:A:1");
        assertThatThrownBy(() -> claim(eventId, rowsBlock, "N1:A:1"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_seating_claims_place");
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_count_stock SET sold = 300, held = 101 "
                + "WHERE block_id = ?", countBlock))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_seating_count_stock_fits");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO seating_claims (id, event_id, place_key, block_id, status, created_at, updated_at)
                VALUES (?, ?, 'N1:A:2', ?, 'SOLD', now(), now())""", UUID.randomUUID(), eventId, rowsBlock))
                .as("a sold seat names its booking")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_seating_claims_booking");
    }

    @Test
    void aChange_needsTheRevision_andIsRefusedOncePlacesAreTaken() {
        save(null, plan(400));

        SeatingPlanService.PlanView changed = save(0L, plan(250));
        assertThat(changed.plan().getRevision()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seating_plan_blocks WHERE plan_id = ?", Integer.class,
                changed.plan().getId())).isEqualTo(3);
        assertThat(jdbc.queryForList("SELECT capacity FROM seating_count_stock WHERE event_id = ?", Integer.class,
                eventId)).containsExactly(250);

        assertThatThrownBy(() -> save(0L, plan(100))).isInstanceOfSatisfying(ApiProblemException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_CHANGED));
        assertThatThrownBy(() -> save(null, plan(100))).isInstanceOfSatisfying(ApiProblemException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_CHANGED));

        claim(eventId, changed.blocks().get(2).getId(), "VIP:T1");
        assertThatThrownBy(() -> save(1L, plan(100))).isInstanceOfSatisfying(ApiProblemException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_IN_USE));
        assertThat(jdbc.queryForObject("SELECT revision FROM seating_plans WHERE event_id = ?", Long.class, eventId))
                .isEqualTo(1);
    }

    @Test
    void anEventWithBookings_cantGetAPlan() {
        UUID booking = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO bookings (id, version, user_email, event_id, confirmation_number, link_token, status,
                                      total_amount, availability_released)
                VALUES (?, 0, 'it@example.com', ?, ?, ?, 'CONFIRMED', 10.00, false)""", booking, eventId,
                "INN-IT-" + booking.toString().substring(0, 8), booking.toString().replace("-", ""));

        assertThatThrownBy(() -> save(null, plan(400))).isInstanceOfSatisfying(ApiProblemException.class, e -> {
            assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.HAS_BOOKINGS);
            assertThat(e.getExtra()).containsEntry("activeBookings", 1L);
        });
        assertThat(service.find(eventId)).isEmpty();
    }

    @Test
    void aSeriesDate_getsTheTemplatesPlan_withItsOwnTicketTypes_once() {
        save(null, plan(400));
        UUID dateFloor = UUID.randomUUID();
        UUID dateGeneral = UUID.randomUUID();
        UUID dateVip = UUID.randomUUID();
        Map<UUID, UUID> mapping = CategoryNameMapping.byName(
                Map.of(floor, "Floor", general, "General", vip, "VIP"),
                Map.of(dateFloor, "floor", dateGeneral, "General", dateVip, "VIP"));

        assertThat(service.copyFromTemplate(eventId, dateId, mapping, "series-generator"))
                .isEqualTo(SeatingPlanService.CopyOutcome.COPIED);
        assertThat(service.copyFromTemplate(eventId, dateId, mapping, "series-generator"))
                .isEqualTo(SeatingPlanService.CopyOutcome.ALREADY_HAS_PLAN);

        SeatingPlanService.PlanView copy = service.find(dateId).orElseThrow();
        assertThat(copy.plan().getCopiedFromEventId()).isEqualTo(eventId);
        assertThat(copy.plan().getLayoutVersionId()).isEqualTo(SeatingMaps.VERSION);
        assertThat(copy.blocks()).extracting(SeatingPlanBlock::getCategoryId)
                .containsExactly(dateFloor, dateGeneral, dateVip);
        assertThat(jdbc.queryForList("SELECT capacity FROM seating_count_stock WHERE event_id = ?", Integer.class,
                dateId)).containsExactly(400);
    }
}
