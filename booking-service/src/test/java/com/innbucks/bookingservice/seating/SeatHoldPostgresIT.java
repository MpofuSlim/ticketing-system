package com.innbucks.bookingservice.seating;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.ApprovedLayoutDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventLookupDTO;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Keeping single seats off sale (TIC-7) against real Postgres, through the
 * real filter chain: a hold on a published plan with sales, what a sale then
 * does, every refusal, release, the record, who may do it, and a race between
 * a hold and a booking of the same seat.
 *
 * <p>The test map ({@link SeatingMaps}): standing F, seated N1 (row A sells
 * 1-4 and 6-10, seat 5 is crew), units VIP (T1, T2). The plan sells Floor on
 * F by count, General on row A of N1 by seat, VIP on T1 and T2.
 */
class SeatHoldPostgresIT extends BookingStockPostgresTestBase {

    @Autowired private SeatingPlanService plans;
    @MockitoBean private SeatingMapClient seatingMapClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final UUID eventId = UUID.randomUUID();
    private final UUID organizer = UUID.randomUUID();
    private final UUID floor = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();
    private final UUID vip = UUID.randomUUID();

    @BeforeEach
    void aPublishedPlan() {
        when(seatingMapClient.approved(SeatingMaps.VERSION)).thenReturn(ApiResult.ok("Version retrieved",
                ApprovedLayoutDTO.builder().versionId(SeatingMaps.VERSION).status("APPROVED").schemaVersion(1)
                        .content(SeatingMaps.content()).build()));
        when(eventServiceClient.getEventInternal(eq(eventId), any())).thenReturn(ApiResult.ok(EventLookupDTO.builder()
                .eventId(eventId).tenantUserUuid(organizer).title("Cup final").totalCapacity(600).build()));
        for (UUID[] c : List.of(new UUID[]{floor}, new UUID[]{general}, new UUID[]{vip})) {
            when(seatServiceClient.getCategory(c[0])).thenReturn(ApiResult.ok(CategoryLookupDTO.builder()
                    .seatCategoryId(c[0]).eventId(eventId).name("Type").price(new BigDecimal("10.00"))
                    .totalSeats(1).build()));
        }
        plans.save(eventId, null, new PlanRequest(SeatingMaps.VERSION, List.of(
                        new PlanRequest.Block(floor, PlanBlockKind.SECTION, "F", null, null, null, 400),
                        new PlanRequest.Block(general, PlanBlockKind.ROWS, "N1", List.of("A"), null, null, null),
                        new PlanRequest.Block(vip, PlanBlockKind.UNITS, "VIP", null, null, List.of("T1", "T2"),
                                null))),
                SeatingMaps.map(), Set.of(floor, general, vip), "organizer@example.com");
        plans.publish(eventId, Map.of(floor, "Floor", general, "General", vip, "VIP"), null,
                "organizer@example.com");
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("ALTER TABLE seating_hold_events DISABLE TRIGGER trg_seating_hold_events_append_only");
        try {
            jdbc.update("DELETE FROM seating_hold_events WHERE event_id = ?", eventId);
        } finally {
            jdbc.update("ALTER TABLE seating_hold_events ENABLE TRIGGER trg_seating_hold_events_append_only");
        }
        jdbc.update("DELETE FROM seating_claims WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM seating_count_stock WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM seating_plans WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE event_id = ?)",
                eventId);
        jdbc.update("DELETE FROM bookings WHERE event_id = ?", eventId);
        releaseTheSweepLock();
        deleteSeeded();
    }

    private String organizerBearer(UUID organizerUuid) {
        return bearer("organizer@example.com", List.of("EVENT_ORGANIZER"),
                Map.of("organizerUuid", organizerUuid.toString()));
    }

    private String staffBearer() {
        return bearer("ops@innbucks.co.zw", List.of("SUPER_ADMIN"), Map.of());
    }

    private MvcResult hold(String auth, String body) throws Exception {
        return mvc.perform(post("/seating-plans/events/" + eventId + "/holds").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    private MvcResult release(String auth, String body) throws Exception {
        return mvc.perform(post("/seating-plans/events/" + eventId + "/holds/release").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    private MvcResult book(String phone, String seatKey) throws Exception {
        return mvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"%s",
                 "seats":[{"categoryId":"%s","seatKey":"%s"}]}
                """.formatted(eventId, phone, general, seatKey))).andReturn();
    }

    private MvcResult bookBest(String phone, int n) throws Exception {
        StringBuilder seats = new StringBuilder();
        for (int i = 0; i < n; i++) {
            seats.append(i == 0 ? "" : ",").append("{\"categoryId\":\"").append(general).append("\"}");
        }
        return mvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"%s","seats":[%s]}
                """.formatted(eventId, phone, seats))).andReturn();
    }

    private JsonNode body(MvcResult r) throws Exception {
        return objectMapper.readTree(r.getResponse().getContentAsString());
    }

    private List<String> claims(String status) {
        return jdbc.queryForList("SELECT place_key FROM seating_claims WHERE event_id = ? AND status = ? "
                + "ORDER BY place_key", String.class, eventId, status);
    }

    @Test
    void seatsKeptOffSale_areNeverSold_showUnavailable_andTheRevisionDoesNotMove() throws Exception {
        long revision = jdbc.queryForObject("SELECT revision FROM seating_plans WHERE event_id = ?", Long.class,
                eventId);
        assertThat(book("+263771234567", "N1:A:7").getResponse().getStatus()).isEqualTo(201);

        MvcResult held = hold(organizerBearer(organizer),
                "{\"seatKeys\":[\"n1:a:1\",\"VIP:T2\"],\"reason\":\"  Camera <b>position</b> \"}");
        assertThat(held.getResponse().getStatus()).as(held.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode data = body(held).path("data");
        assertThat(data.path("held")).extracting(n -> n.path("seatKey").asText()).containsExactly("N1:A:1", "VIP:T2");
        assertThat(data.path("held").get(0).path("reason").asText()).isEqualTo("Camera position");
        assertThat(data.path("held").get(0).path("heldBy").asText()).isEqualTo("You");
        assertThat(claims("BLOCKED")).containsExactly("N1:A:1", "VIP:T2");
        assertThat(jdbc.queryForObject("SELECT revision FROM seating_plans WHERE event_id = ?", Long.class, eventId))
                .isEqualTo(revision);

        // A named sale of a kept-off-sale seat is refused; best available goes around it.
        MvcResult refused = book("+263771234568", "N1:A:1");
        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(refused).path("data").path("errorCode").asText()).isEqualTo(SeatingSale.SEAT_TAKEN);
        UUID best = UUID.fromString(body(bookBest("+263771234569", 1)).path("data").path("id").asText());
        assertThat(jdbc.queryForObject("SELECT seat_key FROM booking_items WHERE booking_id = ?", String.class, best))
                .isEqualTo("N1:A:2");

        // The public availability shows it as unavailable.
        assertThat(mvc.perform(get("/seating-plans/events/" + eventId + "/availability")).andReturn()
                .getResponse().getContentAsString()).contains("\"unavailable\":[\"N1:A:1\"]");
        // Holding it again is a no-op, reported.
        JsonNode again = body(hold(organizerBearer(organizer),
                "{\"seatKeys\":[\"N1:A:1\"],\"reason\":\"Other\"}")).path("data");
        assertThat(again.path("held")).isEmpty();
        assertThat(again.path("alreadyHeld")).extracting(JsonNode::asText).containsExactly("N1:A:1");
        assertThat(jdbc.queryForObject("SELECT hold_reason FROM seating_claims WHERE event_id = ? AND place_key = ?",
                String.class, eventId, "N1:A:1")).isEqualTo("Camera position");
    }

    @Test
    void refusals_changeNothing() throws Exception {
        assertThat(book("+263771234567", "N1:A:7").getResponse().getStatus()).isEqualTo(201);

        MvcResult taken = hold(organizerBearer(organizer),
                "{\"seatKeys\":[\"N1:A:6\",\"N1:A:7\"],\"reason\":\"Camera\"}");
        assertThat(taken.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(taken).path("data").path("errorCode").asText()).isEqualTo(SeatingSale.SEAT_TAKEN);
        assertThat(body(taken).path("data").path("seatKeys")).extracting(JsonNode::asText).containsExactly("N1:A:7");

        for (String key : List.of("N1:A:5", "N1:B:1", "F:1", "ZZ:A:1")) {
            MvcResult bad = hold(organizerBearer(organizer), "{\"seatKeys\":[\"" + key + "\"],\"reason\":\"x\"}");
            assertThat(bad.getResponse().getStatus()).as(key).isEqualTo(400);
            assertThat(body(bad).path("data").path("errorCode").asText()).isEqualTo(SeatHoldService.SEAT_NOT_ON_PLAN);
        }
        MvcResult noReason = hold(organizerBearer(organizer), "{\"seatKeys\":[\"N1:A:6\"]}");
        assertThat(body(noReason).path("data").path("errorCode").asText()).isEqualTo("REASON_REQUIRED");
        MvcResult noSeats = hold(organizerBearer(organizer), "{\"seatKeys\":[],\"reason\":\"x\"}");
        assertThat(body(noSeats).path("data").path("errorCode").asText()).isEqualTo("SEAT_KEYS_REQUIRED");

        assertThat(claims("BLOCKED")).isEmpty();
    }

    @Test
    void release_putsOnlyKeptOffSaleSeatsBack_andEverythingIsRecorded() throws Exception {
        assertThat(book("+263771234567", "N1:A:7").getResponse().getStatus()).isEqualTo(201);
        hold(staffBearer(), "{\"seatKeys\":[\"N1:A:1\",\"N1:A:2\"],\"reason\":\"Wheelchair space\"}");

        // The organizer sees staff's hold as InnBucks; staff see the account.
        JsonNode list = body(mvc.perform(get("/seating-plans/events/" + eventId + "/holds")
                .header("Authorization", organizerBearer(organizer))).andReturn()).path("data");
        assertThat(list.path("count").asInt()).isEqualTo(2);
        assertThat(list.path("seats").get(0).path("heldBy").asText()).isEqualTo("InnBucks");
        assertThat(body(mvc.perform(get("/seating-plans/events/" + eventId + "/holds")
                        .header("Authorization", staffBearer())).andReturn())
                .path("data").path("seats").get(0).path("heldBy").asText()).isEqualTo("ops@innbucks.co.zw");

        JsonNode released = body(release(organizerBearer(organizer),
                "{\"seatKeys\":[\"n1:a:1\",\"N1:A:7\",\"N1:A:9\"],\"reason\":\"Space not needed\"}")).path("data");
        assertThat(released.path("released")).extracting(JsonNode::asText).containsExactly("N1:A:1");
        assertThat(released.path("notHeld")).extracting(JsonNode::asText).containsExactly("N1:A:7", "N1:A:9");
        assertThat(claims("BLOCKED")).containsExactly("N1:A:2");
        assertThat(claims("HELD")).containsExactly("N1:A:7");

        JsonNode history = body(mvc.perform(get("/seating-plans/events/" + eventId + "/holds/history")
                .header("Authorization", organizerBearer(organizer))).andReturn()).path("data");
        assertThat(history).extracting(n -> n.path("action").asText() + " " + n.path("seatKey").asText() + " "
                        + n.path("by").asText())
                .contains("RELEASE N1:A:1 You", "HOLD N1:A:1 InnBucks", "HOLD N1:A:2 InnBucks");

        // The record is never changed or removed, whoever asks.
        assertThatThrownBy(() -> jdbc.update("DELETE FROM seating_hold_events WHERE event_id = ?", eventId))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_hold_events SET reason = 'x' WHERE event_id = ?",
                eventId)).hasMessageContaining("append-only");

        // The released seat sells again.
        assertThat(book("+263771234568", "N1:A:1").getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void onlyTheEventsOrganizerOrWritingStaff_holdSeats() throws Exception {
        assertThat(hold(organizerBearer(UUID.randomUUID()), "{\"seatKeys\":[\"N1:A:1\"],\"reason\":\"x\"}")
                .getResponse().getStatus()).isEqualTo(404);
        assertThat(hold(bearer("officer@innbucks.co.zw", List.of("PRODUCT_OFFICER"), Map.of()),
                "{\"seatKeys\":[\"N1:A:1\"],\"reason\":\"x\"}").getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(post("/seating-plans/events/" + eventId + "/holds")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"seatKeys\":[\"N1:A:1\"],\"reason\":\"x\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(claims("BLOCKED")).isEmpty();
    }

    @Test
    void aHoldAndABookingOfOneSeat_haveOneWinner() throws Exception {
        // N1:A:5 is not on the plan (see the refusal test), so the rounds skip it.
        List<String> seats = List.of("N1:A:1", "N1:A:2", "N1:A:3", "N1:A:4", "N1:A:6");
        for (int round = 0; round < seats.size(); round++) {
            String seat = seats.get(round);
            String phone = "+26377123400" + round;
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch start = new CountDownLatch(1);
            try {
                List<Future<Integer>> results = new ArrayList<>();
                results.add(pool.submit(() -> {
                    start.await();
                    return hold(organizerBearer(organizer),
                            "{\"seatKeys\":[\"" + seat + "\"],\"reason\":\"Race\"}").getResponse().getStatus();
                }));
                results.add(pool.submit(() -> {
                    start.await();
                    return book(phone, seat).getResponse().getStatus();
                }));
                start.countDown();
                int holdStatus = results.get(0).get(60, TimeUnit.SECONDS);
                int bookStatus = results.get(1).get(60, TimeUnit.SECONDS);
                // Exactly one wins; the other is told the seat is taken.
                assertThat(holdStatus == 200 ^ bookStatus == 201).as(seat + " " + holdStatus + "/" + bookStatus)
                        .isTrue();
                assertThat(holdStatus == 200 ? bookStatus : holdStatus).as(seat).isEqualTo(409);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM seating_claims WHERE event_id = ? "
                        + "AND place_key = ?", Integer.class, eventId, seat)).isEqualTo(1);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    // ------------------------------------------------- count blocks (step 2)

    private UUID floorBlock() {
        return jdbc.queryForObject("""
                SELECT b.id FROM seating_plan_blocks b JOIN seating_plans p ON p.id = b.plan_id
                WHERE p.event_id = ? AND b.section_code = 'F'""", UUID.class, eventId);
    }

    private MvcResult setBlock(String auth, UUID blockId, String body) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/seating-plans/events/" + eventId + "/holds/blocks/" + blockId).header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    private MvcResult bookFloor(String phone, int n) throws Exception {
        StringBuilder seats = new StringBuilder();
        for (int i = 0; i < n; i++) {
            seats.append(i == 0 ? "" : ",").append("{\"categoryId\":\"").append(floor).append("\"}");
        }
        return mvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"%s","seats":[%s]}
                """.formatted(eventId, phone, seats))).andReturn();
    }

    @Test
    void aCountBlocksPlacesKeptOffSale_areNeverSold_andMustFitBesideWhatIsSold() throws Exception {
        UUID block = floorBlock();
        MvcResult set = setBlock(organizerBearer(organizer), block, "{\"places\":399,\"reason\":\"Sponsors\"}");
        assertThat(set.getResponse().getStatus()).as(set.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode view = body(set).path("data");
        assertThat(view.path("keptOffSale").asInt()).isEqualTo(399);
        assertThat(view.path("free").asInt()).isEqualTo(1);
        assertThat(view.path("heldBy").asText()).isEqualTo("You");

        // One place left: two tickets are sold out, one sells.
        MvcResult two = bookFloor("+263771234567", 2);
        assertThat(two.getResponse().getStatus()).isEqualTo(409);
        assertThat(bookFloor("+263771234568", 1).getResponse().getStatus()).isEqualTo(201);

        // Keeping all 400 off sale no longer fits beside the one held for a buyer.
        MvcResult tooMany = setBlock(organizerBearer(organizer), block, "{\"places\":400,\"reason\":\"All\"}");
        assertThat(tooMany.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(tooMany).path("data").path("errorCode").asText()).isEqualTo(SeatHoldService.NOT_ENOUGH_PLACES);
        assertThat(body(tooMany).path("data").path("mostYouCanKeep").asInt()).isEqualTo(399);
        assertThat(jdbc.queryForObject("SELECT blocked FROM seating_count_stock WHERE block_id = ?", Integer.class,
                block)).isEqualTo(399);

        // The same number again changes nothing; a reason is required above 0.
        assertThat(setBlock(organizerBearer(organizer), block, "{\"places\":399,\"reason\":\"Sponsors\"}")
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(body(setBlock(organizerBearer(organizer), block, "{\"places\":10}")).path("data")
                .path("errorCode").asText()).isEqualTo("REASON_REQUIRED");

        // The list shows it; 0 puts them all back, and the record has both.
        assertThat(body(mvc.perform(get("/seating-plans/events/" + eventId + "/holds")
                        .header("Authorization", organizerBearer(organizer))).andReturn())
                .path("data").path("blocks").get(0).path("keptOffSale").asInt()).isEqualTo(399);
        JsonNode cleared = body(setBlock(staffBearer(), block, "{\"places\":0}")).path("data");
        assertThat(cleared.path("keptOffSale").asInt()).isZero();
        assertThat(cleared.path("free").asInt()).isEqualTo(399);
        assertThat(jdbc.queryForList("SELECT action || ' ' || places FROM seating_hold_events WHERE event_id = ? "
                + "ORDER BY at", String.class, eventId)).containsExactly("SET 399", "SET 0");
        assertThat(bookFloor("+263771234569", 2).getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void aPlanCantShrinkACountBlockBelowWhatIsKeptOffSale_andOnlyCountBlocksTakeANumber() throws Exception {
        UUID block = floorBlock();
        setBlock(organizerBearer(organizer), block, "{\"places\":300,\"reason\":\"Sponsors\"}");
        long revision = jdbc.queryForObject("SELECT revision FROM seating_plans WHERE event_id = ?", Long.class,
                eventId);
        Throwable shrink = catchThrowableOf(() -> plans.save(eventId, revision, new PlanRequest(SeatingMaps.VERSION,
                List.of(
                        new PlanRequest.Block(block, floor, PlanBlockKind.SECTION, "F", null, null, null, 200,
                                SellMode.BY_COUNT),
                        new PlanRequest.Block(general, PlanBlockKind.ROWS, "N1", List.of("A"), null, null, null),
                        new PlanRequest.Block(vip, PlanBlockKind.UNITS, "VIP", null, null, List.of("T1", "T2"),
                                null))),
                SeatingMaps.map(), Set.of(floor, general, vip), "organizer@example.com"));
        assertThat(shrink).isInstanceOf(com.innbucks.bookingservice.exception.ApiProblemException.class);
        assertThat(((com.innbucks.bookingservice.exception.ApiProblemException) shrink).getErrorCode())
                .isEqualTo("SEATING_PLAN_INVALID");
        assertThat(jdbc.queryForObject("SELECT capacity FROM seating_count_stock WHERE block_id = ?", Integer.class,
                block)).isEqualTo(400);

        UUID seatBlock = jdbc.queryForObject("""
                SELECT b.id FROM seating_plan_blocks b JOIN seating_plans p ON p.id = b.plan_id
                WHERE p.event_id = ? AND b.section_code = 'N1'""", UUID.class, eventId);
        MvcResult notCount = setBlock(organizerBearer(organizer), seatBlock, "{\"places\":1,\"reason\":\"x\"}");
        assertThat(notCount.getResponse().getStatus()).isEqualTo(404);
        assertThat(body(notCount).path("data").path("errorCode").asText()).isEqualTo(SeatHoldService.BLOCK_NOT_FOUND);
    }

    private static Throwable catchThrowableOf(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        return org.assertj.core.api.Assertions.catchThrowable(call);
    }
}
