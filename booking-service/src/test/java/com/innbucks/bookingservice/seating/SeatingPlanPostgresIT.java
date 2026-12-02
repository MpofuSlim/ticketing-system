package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.ApprovedLayoutDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventLookupDTO;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Seating plans and their stock (V38, V39; TIC-6, TIC-36) against real
 * Postgres: what a save writes, the constraints that keep a place from being
 * sold twice or a count from going over, changing a plan in place, the
 * bookings guard and the seating lock that makes it hold, the copy onto a
 * series date, and the endpoints through the real filter chain.
 */
class SeatingPlanPostgresIT extends BookingStockPostgresTestBase {

    @Autowired private SeatingPlanService service;
    @MockitoBean private SeatingMapClient seatingMapClient;

    private final UUID eventId = UUID.randomUUID();
    private final UUID dateId = UUID.randomUUID();
    private final UUID organizer = UUID.randomUUID();
    private final UUID floor = UUID.randomUUID();
    private final UUID vip = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();

    @BeforeEach
    void stubs() {
        when(seatingMapClient.approved(SeatingMaps.VERSION)).thenReturn(ApiResult.ok("Version retrieved",
                ApprovedLayoutDTO.builder().versionId(SeatingMaps.VERSION).status("APPROVED").schemaVersion(1)
                        .content(SeatingMaps.content()).build()));
        when(eventServiceClient.getEventInternal(eq(eventId), any())).thenReturn(ApiResult.ok(EventLookupDTO.builder()
                .eventId(eventId).tenantUserUuid(organizer).title("Cup final").totalCapacity(600).build()));
        when(seatServiceClient.categoriesForEvent(eventId)).thenReturn(ApiResult.ok(List.of(
                CategoryLookupDTO.builder().seatCategoryId(floor).eventId(eventId).name("Floor").build(),
                CategoryLookupDTO.builder().seatCategoryId(vip).eventId(eventId).name("VIP").build(),
                CategoryLookupDTO.builder().seatCategoryId(general).eventId(eventId).name("General").build())));
    }

    @AfterEach
    void cleanUp() {
        for (UUID event : List.of(eventId, dateId)) {
            jdbc.update("DELETE FROM seating_claims WHERE event_id = ?", event);
            jdbc.update("DELETE FROM seating_count_stock WHERE event_id = ?", event);
            jdbc.update("DELETE FROM seating_plans WHERE event_id = ?", event);
            jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE event_id = ?)",
                    event);
            jdbc.update("DELETE FROM bookings WHERE event_id = ?", event);
        }
        deleteSeeded();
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

    private void booking(UUID event, String status) {
        UUID booking = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO bookings (id, version, user_email, event_id, confirmation_number, link_token, status,
                                      total_amount, availability_released)
                VALUES (?, 0, 'it@example.com', ?, ?, ?, ?, 10.00, false)""", booking, event,
                "INN-IT-" + booking.toString().substring(0, 8), booking.toString().replace("-", ""), status);
    }

    private String organizerBearer(UUID organizerUuid) {
        return bearer("organizer@example.com", List.of("EVENT_ORGANIZER"),
                Map.of("organizerUuid", organizerUuid.toString()));
    }

    // ------------------------------------------------------------ the model

    @Test
    void aSave_writesThePlan_itsBlocks_andACounterPerCountBlock() {
        SeatingPlanService.PlanView view = save(null, plan(400));

        assertThat(jdbc.queryForList(
                "SELECT kind, sell_mode, section_code, places, capacity, place_count FROM seating_plan_blocks "
                        + "WHERE plan_id = ? ORDER BY position", view.plan().getId()))
                .extracting(r -> r.get("kind") + "|" + r.get("sell_mode") + "|" + r.get("section_code") + "|"
                        + r.get("places") + "|" + r.get("capacity") + "|" + r.get("place_count"))
                .containsExactly("SECTION|BY_COUNT|F|null|400|400", "ROWS|BY_SEAT|N1|[\"A\"]|null|9",
                        "UNITS|BY_SEAT|VIP|[\"T1\",\"T2\"]|null|2");
        assertThat(jdbc.queryForList("SELECT capacity, sold, held FROM seating_count_stock WHERE event_id = ?",
                eventId)).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("capacity", 400).containsEntry("sold", 0).containsEntry("held", 0));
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
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_plan_blocks SET capacity = NULL WHERE id = ?",
                countBlock))
                .as("a count block keeps its capacity")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_seating_plan_blocks_count_capacity");
    }

    @Test
    void aChange_keepsBlocksInPlace_swapsPositions_andKeepsWhatIsTaken() {
        SeatingPlanService.PlanView first = save(null, plan(400));
        SeatingPlanBlock floorBlock = first.blocks().get(0);
        SeatingPlanBlock vipBlock = first.blocks().get(2);
        claim(eventId, vipBlock.getId(), "VIP:T1");

        PlanRequest swapped = new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(vipBlock.getId(), vip, PlanBlockKind.UNITS, "VIP", null, null,
                        List.of("T1", "T2"), null, null),
                new PlanRequest.Block(floorBlock.getId(), floor, PlanBlockKind.SECTION, "F", null, null, null, 450,
                        null)));
        SeatingPlanService.PlanView changed = save(0L, swapped);

        assertThat(changed.plan().getRevision()).isEqualTo(1);
        assertThat(changed.blocks()).extracting(SeatingPlanBlock::getId)
                .containsExactly(vipBlock.getId(), floorBlock.getId());
        assertThat(changed.takenByBlock()).containsEntry(vipBlock.getId(), 1L);
        assertThat(jdbc.queryForObject("SELECT capacity FROM seating_count_stock WHERE block_id = ?", Integer.class,
                floorBlock.getId())).isEqualTo(450);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seating_plan_blocks WHERE plan_id = ?", Integer.class,
                changed.plan().getId())).as("the rows block was removed").isEqualTo(2);

        PlanRequest dropsTheVip = new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(floorBlock.getId(), floor, PlanBlockKind.SECTION, "F", null, null, null, 450,
                        null)));
        Throwable refused = catchThrowable(() -> save(1L, dropsTheVip));
        assertThat(refused).isInstanceOfSatisfying(ApiProblemException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanValidator.INVALID));
        assertThat(jdbc.queryForObject("SELECT revision FROM seating_plans WHERE event_id = ?", Long.class, eventId))
                .isEqualTo(1);
        assertThatThrownBy(() -> save(0L, plan(100))).isInstanceOfSatisfying(ApiProblemException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.PLAN_CHANGED));
    }

    @Test
    void anEventWithBookings_cantGetAPlan_evenOneWhosePaymentMayStillLand() {
        booking(eventId, "CONFIRMED");
        assertThatThrownBy(() -> save(null, plan(400))).isInstanceOfSatisfying(ApiProblemException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.HAS_BOOKINGS));

        jdbc.update("UPDATE bookings SET status = 'CANCELLED', cancel_reason = 'EXPIRED', "
                + "payment_open_until = now() AT TIME ZONE 'UTC' + interval '20 minutes' WHERE event_id = ?", eventId);
        assertThatThrownBy(() -> save(null, plan(400))).isInstanceOfSatisfying(ApiProblemException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.HAS_BOOKINGS));

        jdbc.update("UPDATE bookings SET payment_open_until = NULL WHERE event_id = ?", eventId);
        assertThat(save(null, plan(400)).plan().getRevision()).isZero();
    }

    @Test
    void aFirstPlan_waitsForABookingBeingMade_thenSeesIt() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> booking = pool.submit(() -> tx.executeWithoutResult(status -> {
                service.requireNoPlanForBooking(eventId);
                booking(eventId, "PENDING");
                locked.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Throwable> planSave = pool.submit(() -> catchThrowable(() -> save(null, plan(400))));
            Thread.sleep(300);
            assertThat(planSave.isDone()).as("the save waits for the booking's transaction").isFalse();
            release.countDown();
            booking.get(10, TimeUnit.SECONDS);
            assertThat(planSave.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(ApiProblemException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(SeatingPlanService.HAS_BOOKINGS));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aSeriesDate_getsTheTemplatesPlan_andApplyReplacesOnlyAnUntouchedCopy() {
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
        assertThat(copy.blocks()).extracting(SeatingPlanBlock::getCategoryId)
                .containsExactly(dateFloor, dateGeneral, dateVip);

        save(0L, plan(300));
        assertThat(service.applyTemplate(eventId, dateId, mapping, "staff"))
                .isEqualTo(SeatingPlanService.CopyOutcome.UPDATED);
        assertThat(jdbc.queryForList("SELECT capacity FROM seating_count_stock WHERE event_id = ?", Integer.class,
                dateId)).containsExactly(300);

        claim(dateId, service.find(dateId).orElseThrow().blocks().get(2).getId(), "VIP:T1");
        assertThat(service.applyTemplate(eventId, dateId, mapping, "staff"))
                .isEqualTo(SeatingPlanService.CopyOutcome.KEPT_SOLD);
    }

    // ------------------------------------------------------------ publish (TIC-37)

    @Test
    void publishing_throughTheEndpoint_checksEveryTicketType_andADraftGoesBackOnlyWhileNothingIsTaken()
            throws Exception {
        save(null, new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(floor, PlanBlockKind.SECTION, "F", null, null, null, 400),
                new PlanRequest.Block(vip, PlanBlockKind.UNITS, "VIP", null, null, List.of("T1"), null))));

        mvc.perform(post("/seating-plans/events/" + eventId + "/publish")
                        .header("Authorization", organizerBearer(organizer)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("SEATING_PLAN_INVALID"))
                .andExpect(jsonPath("$.data.blocks['categories[" + general + "]']")
                        .value("General has no places on the map. Give it a block, or remove the ticket type."));
        assertThat(jdbc.queryForObject("SELECT status FROM seating_plans WHERE event_id = ?", String.class, eventId))
                .isEqualTo("DRAFT");

        save(0L, plan(400));
        mvc.perform(post("/seating-plans/events/" + eventId + "/publish")
                        .header("Authorization", organizerBearer(UUID.randomUUID())))
                .andExpect(status().isNotFound());
        mvc.perform(post("/seating-plans/events/" + eventId + "/publish")
                        .header("Authorization", organizerBearer(organizer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.plan.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.data.plan.publishedAt").exists())
                .andExpect(jsonPath("$.data.plan.publishedBy").doesNotExist())
                .andExpect(jsonPath("$.data.dates").doesNotExist());
        mvc.perform(post("/seating-plans/events/" + eventId + "/publish")
                        .header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"dates\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("NOT_A_SERIES_TEMPLATE"));

        // A published plan can't lose a ticket type through a save.
        mvc.perform(put("/seating-plans/events/" + eventId).header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"revision":1,"layoutVersionId":"%s","blocks":[
                                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","capacity":400}]}
                                """.formatted(SeatingMaps.VERSION, floor)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.blocks['categories[" + vip + "]']").exists());

        claim(eventId, service.find(eventId).orElseThrow().blocks().get(2).getId(), "VIP:T1");
        mvc.perform(post("/seating-plans/events/" + eventId + "/unpublish")
                        .header("Authorization", organizerBearer(organizer)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("PLAN_IN_USE"))
                .andExpect(jsonPath("$.data.placesTaken").value(1));
        jdbc.update("DELETE FROM seating_claims WHERE event_id = ?", eventId);
        mvc.perform(post("/seating-plans/events/" + eventId + "/unpublish")
                        .header("Authorization", organizerBearer(organizer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.publishedAt").doesNotExist());
    }

    @Test
    void aDateMadeFromAPublishedTemplate_comesOutPublished_andTheDatabaseKeepsStatusAndTimeTogether() {
        save(null, plan(400));
        service.publish(eventId, Map.of(floor, "Floor", general, "General", vip, "VIP"), 600, "staff");
        Map<UUID, UUID> mapping = Map.of(floor, UUID.randomUUID(), general, UUID.randomUUID(), vip, UUID.randomUUID());

        assertThat(service.copyFromTemplate(eventId, dateId, mapping, "series-generator"))
                .isEqualTo(SeatingPlanService.CopyOutcome.COPIED);
        assertThat(service.find(dateId).orElseThrow().plan().getStatus()).isEqualTo(SeatingPlanStatus.PUBLISHED);

        assertThatThrownBy(() -> jdbc.update("UPDATE seating_plans SET published_at = NULL WHERE event_id = ?",
                dateId)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_plans SET status = 'LIVE' WHERE event_id = ?",
                dateId)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    // ------------------------------------------------------------ the endpoints

    @Test
    void colours_areSavedAndReadBack_throughTheEndpoint_andKeptWhenLeftOut() throws Exception {
        String body = """
                {"layoutVersionId":"%s","blocks":[
                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","capacity":400}],
                 "categoryColours":{"%s":"#3B82F6"}}
                """.formatted(SeatingMaps.VERSION, floor, floor);
        mvc.perform(put("/seating-plans/events/" + eventId).header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categoryColours['" + floor + "']").value("#3b82f6"));
        assertThat(jdbc.queryForObject("SELECT category_colours FROM seating_plans WHERE event_id = ?",
                String.class, eventId)).isEqualTo("{\"" + floor + "\":\"#3b82f6\"}");

        mvc.perform(put("/seating-plans/events/" + eventId).header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"revision":0,"layoutVersionId":"%s","blocks":[
                                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","capacity":300}]}
                                """.formatted(SeatingMaps.VERSION, floor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categoryColours['" + floor + "']").value("#3b82f6"));

        mvc.perform(post("/seating-plans/events/" + eventId + "/check")
                        .header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"layoutVersionId":"%s","blocks":[
                                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","capacity":300}],
                                 "categoryColours":{"%s":"gold"}}
                                """.formatted(SeatingMaps.VERSION, floor, floor)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.blocks['categoryColours." + floor + "']")
                        .value("Use a colour like #3b82f6."));
    }

    @Test
    void featuresAndZones_areSavedReadBackKeptAndCopiedToADate() throws Exception {
        String body = """
                {"layoutVersionId":"%s","blocks":[
                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","capacity":200,"zoneName":"Golden Circle",
                   "zoneShape":[{"x":0.3,"y":0.1},{"x":0.7,"y":0.1},{"x":0.7,"y":0.25},{"x":0.3,"y":0.25}]},
                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","capacity":300,"zoneName":"General Floor"}],
                 "features":[{"type":"stage","name":"Main stage",
                   "shape":[{"x":0.4,"y":0.02},{"x":0.6,"y":0.02},{"x":0.6,"y":0.08}]}]}
                """.formatted(SeatingMaps.VERSION, vip, floor);
        mvc.perform(put("/seating-plans/events/" + eventId).header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.features[0].type").value("STAGE"))
                .andExpect(jsonPath("$.data.features[0].at").doesNotExist())
                .andExpect(jsonPath("$.data.blocks[0].zoneName").value("Golden Circle"))
                .andExpect(jsonPath("$.data.blocks[0].zoneShape[2].x").value(0.7))
                .andExpect(jsonPath("$.data.blocks[1].zoneName").value("General Floor"))
                .andExpect(jsonPath("$.data.blocks[1].zoneShape").doesNotExist());
        assertThat(jdbc.queryForObject("SELECT zone_name FROM seating_plan_blocks b JOIN seating_plans p "
                + "ON p.id = b.plan_id WHERE p.event_id = ? AND b.position = 0", String.class, eventId))
                .isEqualTo("Golden Circle");

        // Left out: the plan keeps its features. Blocks are sent whole, so a block without a zone has none.
        mvc.perform(put("/seating-plans/events/" + eventId).header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"revision":0,"layoutVersionId":"%s","blocks":[
                                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","capacity":500}]}
                                """.formatted(SeatingMaps.VERSION, floor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.features[0].name").value("Main stage"))
                .andExpect(jsonPath("$.data.blocks[0].zoneName").doesNotExist());

        save(1L, new PlanRequest(SeatingMaps.VERSION, List.of(new PlanRequest.Block(null, floor,
                PlanBlockKind.SECTION, "F", null, null, null, 500, null, "Pit",
                List.of(new SeatingMapContent.Point(0.2, 0.2), new SeatingMapContent.Point(0.5, 0.2),
                        new SeatingMapContent.Point(0.5, 0.4)))), null, null));
        UUID dateFloor = UUID.randomUUID();
        assertThat(service.copyFromTemplate(eventId, dateId, Map.of(floor, dateFloor), "series-generator"))
                .isEqualTo(SeatingPlanService.CopyOutcome.COPIED);
        SeatingPlanService.PlanView copy = service.find(dateId).orElseThrow();
        assertThat(copy.plan().getFeatures()).extracting(PlanFeature::type).containsExactly("STAGE");
        assertThat(copy.blocks().get(0).getZoneName()).isEqualTo("Pit");
        assertThat(copy.blocks().get(0).getZoneShape()).hasSize(3);

        mvc.perform(post("/seating-plans/events/" + eventId + "/check")
                        .header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"layoutVersionId":"%s","blocks":[
                                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","capacity":300,
                                   "zoneShape":[{"x":0.5,"y":0.4},{"x":0.95,"y":0.4},{"x":0.95,"y":0.6}]}],
                                 "features":[{"type":"HELIPAD","shape":[{"x":0.1,"y":0.1},{"x":0.2,"y":0.1},
                                   {"x":0.2,"y":0.2}]}]}
                                """.formatted(SeatingMaps.VERSION, floor)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.blocks['blocks[0].zoneShape']")
                        .value("The zone must lie inside section F."))
                .andExpect(jsonPath("$.data.blocks['features[0].type']").exists());
    }

    @Test
    void theOrganizer_savesAndReadsThePlan_andAnotherOrganizerSeesNothing() throws Exception {
        String body = """
                {"layoutVersionId":"%s","blocks":[
                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","capacity":400},
                  {"categoryId":"%s","kind":"ROWS","sectionCode":"N1","rows":["A"],"sellMode":"BY_COUNT"}]}
                """.formatted(SeatingMaps.VERSION, floor, general);

        String saved = mvc.perform(put("/seating-plans/events/" + eventId)
                        .header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(0))
                .andExpect(jsonPath("$.data.totalPlaces").value(409))
                .andExpect(jsonPath("$.data.blocks[1].sellMode").value("BY_COUNT"))
                .andExpect(jsonPath("$.data.blocks[1].capacity").value(9))
                .andExpect(jsonPath("$.data.updatedBy").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(saved, "$.data.planId")).isNotBlank();

        mvc.perform(get("/seating-plans/events/" + eventId).header("Authorization", organizerBearer(organizer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.blocks.length()").value(2));
        mvc.perform(get("/seating-plans/events/" + eventId)
                        .header("Authorization", organizerBearer(UUID.randomUUID())))
                .andExpect(status().isNotFound());
        mvc.perform(put("/seating-plans/events/" + eventId).header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("PLAN_CHANGED"))
                .andExpect(jsonPath("$.data.revision").value(0));
        mvc.perform(post("/seating-plans/events/" + eventId + "/check")
                        .header("Authorization", organizerBearer(organizer))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"layoutVersionId":"%s","blocks":[
                                  {"categoryId":"%s","kind":"SECTION","sectionCode":"F","sellMode":"BY_SEAT"}]}
                                """.formatted(SeatingMaps.VERSION, floor)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("SEATING_PLAN_INVALID"))
                .andExpect(jsonPath("$.data.blocks['blocks[0].sellMode']").exists());
    }

    @Test
    void aBookingOnADraftPlan_isRefused_untilThePlanIsPublished() throws Exception {
        category(eventId, general, "General", 100);
        save(null, plan(400));

        mvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                        {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"+263771234567",
                         "seats":[{"categoryId":"%s"}]}""".formatted(eventId, general)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("SEATING_PLAN_NOT_PUBLISHED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE event_id = ?", Integer.class, eventId))
                .isZero();
    }

    @Test
    void theInternalCalls_needTheToken_andAnswerPlacesAndCopy() throws Exception {
        mvc.perform(get("/bookings/internal/seating-plans/" + eventId + "/places"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/bookings/internal/seating-plans/" + eventId + "/places")
                        .header("X-Internal-Token", internalToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasPlan").value(false));

        save(null, plan(400));
        mvc.perform(get("/bookings/internal/seating-plans/" + eventId + "/places")
                        .header("X-Internal-Token", internalToken))
                .andExpect(jsonPath("$.data.hasPlan").value(true))
                .andExpect(jsonPath("$.data.places").value(411));
        mvc.perform(post("/bookings/internal/seating-plans/copy").header("X-Internal-Token", internalToken)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"templateEventId":"%s","dateEventId":"%s",
                                 "categoryIds":{"%s":"%s","%s":"%s","%s":"%s"}}""".formatted(eventId, dateId,
                                floor, UUID.randomUUID(), general, UUID.randomUUID(), vip, UUID.randomUUID())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("COPIED"));
    }

    @Test
    void theCategorySeatingCall_answersPlacesAndTakenPerTicketType_andLeavesOtherTypesOut() throws Exception {
        UUID notOnAPlan = UUID.randomUUID();
        String url = "/bookings/internal/categories/seating?categoryIds=" + floor + "," + general + "," + vip
                + "," + notOnAPlan;
        mvc.perform(get(url)).andExpect(status().isUnauthorized());

        SeatingPlanService.PlanView view = save(null, plan(400));
        Map<String, UUID> blockIds = new java.util.HashMap<>();
        jdbc.queryForList("SELECT id, section_code FROM seating_plan_blocks WHERE plan_id = ?", view.plan().getId())
                .forEach(r -> blockIds.put((String) r.get("section_code"), (UUID) r.get("id")));
        claim(eventId, blockIds.get("N1"), "N1:A:1");
        claim(eventId, blockIds.get("N1"), "N1:A:2");
        claim(eventId, blockIds.get("VIP"), "VIP:T1");
        jdbc.update("UPDATE seating_count_stock SET sold = 30, held = 5 WHERE block_id = ?", blockIds.get("F"));

        mvc.perform(get(url).header("X-Internal-Token", internalToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[?(@.categoryId=='%s')].places".formatted(floor)).value(400))
                .andExpect(jsonPath("$.data[?(@.categoryId=='%s')].taken".formatted(floor)).value(35))
                .andExpect(jsonPath("$.data[?(@.categoryId=='%s')].places".formatted(general)).value(9))
                .andExpect(jsonPath("$.data[?(@.categoryId=='%s')].taken".formatted(general)).value(2))
                .andExpect(jsonPath("$.data[?(@.categoryId=='%s')].places".formatted(vip)).value(2))
                .andExpect(jsonPath("$.data[?(@.categoryId=='%s')].taken".formatted(vip)).value(1))
                .andExpect(jsonPath("$.data[?(@.categoryId=='%s')]".formatted(notOnAPlan)).isEmpty());
        mvc.perform(get("/bookings/internal/categories/seating").header("X-Internal-Token", internalToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }
}
