package com.innbucks.bookingservice.seating;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.ApprovedLayoutDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.security.Buyer;
import com.innbucks.bookingservice.service.BookingExpirationService;
import com.innbucks.bookingservice.service.BookingService;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Booking on a published seating plan (TIC-40, TIC-39) against real Postgres:
 * best available and by section, holds that payment turns into sales, every
 * path that puts places back, a late payment taking its seats back, races
 * that must never sell a place twice, and the existing features (price tiers,
 * add-on limits, promo codes, assigned numbers) counted exactly on a plan.
 *
 * <p>The test map ({@link SeatingMaps}): standing F, seated N1 (row A sells
 * 1-4 and 6-10, seat 5 is crew), units VIP (T1, T2). The plan sells Floor on
 * F by count (400), General on row A of N1 by seat (9), VIP on T1 and T2.
 */
class SeatedBookingPostgresIT extends BookingStockPostgresTestBase {

    @Autowired private SeatingPlanService plans;
    @Autowired private BookingService bookingService;
    @Autowired private BookingExpirationService expirationService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    @MockitoBean private SeatingMapClient seatingMapClient;

    private final UUID eventId = UUID.randomUUID();
    private final UUID organizer = UUID.randomUUID();
    private final UUID floor = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();
    private final UUID vip = UUID.randomUUID();
    private final UUID earlyTier = UUID.randomUUID();
    private final UUID parking = UUID.randomUUID();

    @BeforeEach
    void stubsAndAPublishedPlan() {
        when(seatingMapClient.approved(SeatingMaps.VERSION)).thenReturn(ApiResult.ok("Version retrieved",
                ApprovedLayoutDTO.builder().versionId(SeatingMaps.VERSION).status("APPROVED").schemaVersion(1)
                        .content(SeatingMaps.content()).build()));
        planCategory(floor, "Floor", null);
        planCategory(general, "General", null);
        planCategory(vip, "VIP", null);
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
        jdbc.update("DELETE FROM seating_claims WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM seating_count_stock WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM seating_plans WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE event_id = ?)",
                eventId);
        jdbc.update("DELETE FROM bookings WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM promo_codes WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM category_number_series WHERE event_id = ?", eventId);
        releaseTheSweepLock();
        deleteSeeded();
    }

    /** A ticket type seat-service knows; no category_inventory row: a plan event never uses one. */
    private void planCategory(UUID id, String name, CategoryLookupDTO.CategoryLookupDTOBuilder extra) {
        CategoryLookupDTO.CategoryLookupDTOBuilder b = extra != null ? extra : CategoryLookupDTO.builder();
        when(seatServiceClient.getCategory(id)).thenReturn(ApiResult.ok(b.seatCategoryId(id).eventId(eventId)
                .name(name).price(new BigDecimal("10.00")).totalSeats(1).build()));
    }

    private MvcResult book(String phone, String seatsJson) throws Exception {
        return book(phone, seatsJson, null);
    }

    private MvcResult book(String phone, String seatsJson, String promoCode) throws Exception {
        String promo = promoCode == null ? "" : ",\"promoCode\":\"" + promoCode + "\"";
        return mvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"%s","seats":[%s]%s}
                """.formatted(eventId, phone, seatsJson, promo))).andReturn();
    }

    private static String tickets(UUID category, String section, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(i == 0 ? "" : ",").append("{\"categoryId\":\"").append(category).append("\"");
            if (section != null) {
                sb.append(",\"sectionCode\":\"").append(section).append("\"");
            }
            sb.append("}");
        }
        return sb.toString();
    }

    private JsonNode body(MvcResult r) throws Exception {
        return objectMapper.readTree(r.getResponse().getContentAsString());
    }

    private UUID bookingId(MvcResult r) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(201);
        return UUID.fromString(body(r).path("data").path("id").asText());
    }

    private List<String> claims(String status) {
        return jdbc.queryForList("SELECT place_key FROM seating_claims WHERE event_id = ? AND status = ? "
                + "ORDER BY place_key", String.class, eventId, status);
    }

    private Map<String, Object> floorStock() {
        return jdbc.queryForMap("SELECT s.sold, s.held FROM seating_count_stock s WHERE s.event_id = ?", eventId);
    }

    private List<String> seatKeys(UUID bookingId) {
        return jdbc.queryForList("SELECT seat_key FROM booking_items WHERE booking_id = ? ORDER BY seat_number",
                String.class, bookingId);
    }

    private String errorCode(MvcResult r) throws Exception {
        return body(r).path("data").path("errorCode").asText();
    }

    // ------------------------------------------------------------ the sale

    @Test
    void bestAvailable_holdsABookingsSeatsTogether_andPaymentSellsThem() throws Exception {
        claimElsewhere("N1:A:2");

        UUID booking = bookingId(book("+263771234567", tickets(general, null, 3)));

        assertThat(seatKeys(booking)).as("the first three side by side, skipping a taken seat")
                .containsExactly("N1:A:3", "N1:A:4", "N1:A:6");
        assertThat(claims("HELD")).containsExactly("N1:A:3", "N1:A:4", "N1:A:6");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM category_inventory WHERE category_id = ?",
                Integer.class, general)).as("a plan event never uses the category counter").isZero();

        var confirmed = bookingService.confirmBooking(booking, null);

        assertThat(claims("SOLD")).containsExactly("N1:A:3", "N1:A:4", "N1:A:6");
        assertThat(claims("HELD")).isEmpty();
        assertThat(confirmed.getItems()).extracting(i -> i.getSeatLabel())
                .containsExactlyInAnyOrder("Section N1, Row A, Seat 3", "Section N1, Row A, Seat 4",
                        "Section N1, Row A, Seat 6");
        assertThat(confirmed.getItems()).extracting(i -> i.getSeatSection()).containsOnly("N1");
        // TIC-43: each ticket names the gates that serve its section, as the map named them at the sale.
        assertThat(confirmed.getItems()).extracting(i -> i.getGateLabel()).containsOnly("North Gate or Gate 2");
        assertThat(confirmed.getItems()).allSatisfy(i -> assertThat(i.getSeatGates())
                .extracting(g -> g.getCode()).containsExactly("G1", "G2"));
        assertThat(jdbc.queryForList("SELECT seating_gates FROM booking_items WHERE booking_id = ?", String.class,
                booking)).allSatisfy(json -> assertThat(json).contains("\"code\":\"G1\"").contains("North Gate"));
    }

    @Test
    void aSectionSoldByCount_holdsThenSells_andTheTicketNamesTheSection() throws Exception {
        UUID booking = bookingId(book("+263771234567", tickets(floor, "f", 2)));

        assertThat(jdbc.queryForList("SELECT seating_section || '|' || COALESCE(seat_key, '-') FROM booking_items "
                + "WHERE booking_id = ?", String.class, booking)).containsOnly("F|-");
        assertThat(jdbc.queryForList("SELECT COALESCE(seating_gates, 'none') FROM booking_items WHERE booking_id = ?",
                String.class, booking)).as("a section the map gives no gate stores none").containsOnly("none");
        assertThat(floorStock()).containsEntry("held", 2).containsEntry("sold", 0);

        bookingService.confirmBooking(booking, null);

        assertThat(floorStock()).containsEntry("held", 0).containsEntry("sold", 2);
    }

    @Test
    void whatThePlanDoesNotSell_isRefused_andNothingIsHeld() throws Exception {
        UUID stranger = UUID.randomUUID();
        planCategory(stranger, "Balcony", null);

        MvcResult wrongSection = book("+263771234567", tickets(general, "F", 1));
        assertThat(wrongSection.getResponse().getStatus()).isEqualTo(400);
        assertThat(errorCode(wrongSection)).isEqualTo(SeatingSale.SECTION_NOT_ON_SALE);

        MvcResult notOnPlan = book("+263771234567", tickets(stranger, null, 1));
        assertThat(notOnPlan.getResponse().getStatus()).isEqualTo(400);
        assertThat(errorCode(notOnPlan)).isEqualTo(SeatingSale.NOT_ON_PLAN);

        MvcResult tooManyUnits = book("+263771234567", tickets(vip, null, 3));
        assertThat(tooManyUnits.getResponse().getStatus()).isEqualTo(409);
        assertThat(errorCode(tooManyUnits)).isEqualTo(SeatingSale.TICKET_TYPE_SOLD_OUT);

        MvcResult tooManyInSection = book("+263771234567", tickets(general, "N1", 10));
        assertThat(tooManyInSection.getResponse().getStatus()).isEqualTo(409);
        assertThat(errorCode(tooManyInSection)).isEqualTo(SeatingSale.SECTION_SOLD_OUT);
        assertThat(body(tooManyInSection).path("data").path("sectionCode").asText()).isEqualTo("N1");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE event_id = ?", Integer.class, eventId))
                .isZero();
        assertThat(claims("HELD")).isEmpty();
        assertThat(floorStock()).containsEntry("held", 0);
    }

    @Test
    void aPlanChangedAfterTheBookingReadIt_isRefused() {
        var plan = plans.find(eventId).orElseThrow();
        jdbc.update("UPDATE seating_plans SET revision = revision + 1 WHERE event_id = ?", eventId);
        SeatingSale sale = AopTestUtils.getUltimateTargetObject(seatingSale);
        new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(s ->
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> sale.lockForBooking(eventId,
                                new SeatingSale.SalePlan(plan.plan().getId(), plan.plan().getRevision(),
                                        SeatingMaps.map(), plan.blocks())))
                        .isInstanceOfSatisfying(com.innbucks.bookingservice.exception.ApiProblemException.class,
                                e -> assertThat(e.getErrorCode()).isEqualTo(SeatingSale.PLAN_CHANGED)));
    }

    @Autowired private SeatingSale seatingSale;

    // ------------------------------------------------------------ releases

    @Test
    void everyWayABookingEnds_putsItsPlacesBack() throws Exception {
        // A customer's cancel of a hold.
        UUID cancelled = bookingId(book("+263771234567", tickets(general, null, 2) + "," + tickets(floor, null, 1)));
        bookingService.cancelBooking(cancelled, Buyer.NOBODY, true);
        assertThat(claims("HELD")).isEmpty();
        assertThat(floorStock()).containsEntry("held", 0);

        // The expiry sweep.
        UUID lapsed = bookingId(book("+263771234568", tickets(general, null, 1) + "," + tickets(floor, null, 1)));
        jdbc.update("UPDATE bookings SET expires_at = ? WHERE id = ?",
                LocalDateTime.now(ZoneOffset.UTC).minusMinutes(5), lapsed);
        holdTheSweepLock();
        AopTestUtils.<BookingExpirationService>getUltimateTargetObject(expirationService).expirePending();
        assertThat(statusOf(lapsed)).isEqualTo("CANCELLED");
        assertThat(claims("HELD")).isEmpty();
        assertThat(floorStock()).containsEntry("held", 0);

        // An admin's reversal of a paid booking.
        when(eventServiceClient.releaseAvailability(org.mockito.ArgumentMatchers.eq(eventId),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(ApiResult.ok(released()));
        UUID paid = bookingId(book("+263771234569", tickets(vip, null, 1) + "," + tickets(floor, null, 2)));
        bookingService.confirmBooking(paid, null);
        assertThat(claims("SOLD")).containsExactly("VIP:T1");
        assertThat(floorStock()).containsEntry("sold", 2);
        bookingService.reverseConfirmedBooking(paid, "admin@innbucks.co.zw");
        assertThat(claims("SOLD")).isEmpty();
        assertThat(floorStock()).containsEntry("sold", 0).containsEntry("held", 0);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seating_claims WHERE event_id = ?", Integer.class,
                eventId)).isZero();
    }

    @Test
    void aLatePayment_takesItsSeatsBack_whileTheyAreStillFree() throws Exception {
        UUID first = bookingId(book("+263771234567", tickets(general, null, 2) + "," + tickets(floor, null, 1)));
        List<String> seats = seatKeys(first);
        bookingService.cancelBooking(first, Buyer.NOBODY, true);
        assertThat(claims("HELD")).isEmpty();

        bookingService.confirmBooking(first, null);

        assertThat(statusOf(first)).isEqualTo("CONFIRMED");
        assertThat(claims("SOLD")).containsExactlyElementsOf(seats.stream().filter(java.util.Objects::nonNull)
                .sorted().toList());
        assertThat(floorStock()).containsEntry("sold", 1).containsEntry("held", 0);

        // Taken by someone else meanwhile: the late payment gets no ticket.
        UUID second = bookingId(book("+263771234568", tickets(vip, null, 1)));
        bookingService.cancelBooking(second, Buyer.NOBODY, true);
        UUID third = bookingId(book("+263771234569", tickets(vip, null, 1)));
        assertThat(seatKeys(third)).containsExactly("VIP:T1");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> bookingService.confirmBooking(second, null))
                .isInstanceOf(com.innbucks.bookingservice.exception.BookingConflictException.class);
        assertThat(statusOf(second)).isEqualTo("CANCELLED");
        assertThat(claims("HELD")).containsExactly("VIP:T1");
    }

    // ------------------------------------------------------------ races

    @Test
    void aBurstOfBookings_neverSellsAPlaceTwice() throws Exception {
        List<MvcResult> vipResults = burst(24, i -> book("+26377100" + String.format("%04d", i),
                tickets(vip, null, 1)));
        List<MvcResult> generalResults = burst(20, i -> book("+26377200" + String.format("%04d", i),
                tickets(general, "N1", 1)));

        assertThat(vipResults.stream().filter(r -> r.getResponse().getStatus() == 201)).hasSize(2);
        assertThat(vipResults.stream().filter(r -> r.getResponse().getStatus() == 409)).hasSize(22);
        assertThat(generalResults.stream().filter(r -> r.getResponse().getStatus() == 201)).hasSize(9);
        assertThat(generalResults.stream().filter(r -> r.getResponse().getStatus() == 409)).hasSize(11);
        assertThat(claims("HELD")).hasSize(11).doesNotHaveDuplicates();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM booking_items i JOIN bookings b ON b.id = i.booking_id
                WHERE b.event_id = ? AND i.seat_key IS NOT NULL""", Integer.class, eventId)).isEqualTo(11);
    }

    // ------------------------------------------------------------ TIC-39

    @Test
    void aPriceTiersQuantity_isExactOnAPlan() throws Exception {
        String inAWeek = LocalDateTime.now(ZoneOffset.UTC).plusDays(7).withNano(0) + "Z";
        planCategory(floor, "Floor", CategoryLookupDTO.builder().priceTiers(List.of(
                CategoryLookupDTO.PriceTier.builder().id(earlyTier).name("Early bird")
                        .price(new BigDecimal("5.00")).endsAt(inAWeek).quantity(10).build())));

        List<MvcResult> results = burst(30, i -> book("+26377300" + String.format("%04d", i),
                tickets(floor, null, 1)));

        assertThat(results).allSatisfy(r -> assertThat(r.getResponse().getStatus())
                .as(r.getResponse().getContentAsString()).isEqualTo(201));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM booking_items i JOIN bookings b ON b.id = i.booking_id
                WHERE b.event_id = ? AND i.price_tier_id = ?""", Integer.class, eventId, earlyTier)).isEqualTo(10);
        assertThat(floorStock()).containsEntry("held", 30);
    }

    @Test
    void anAddOnsLimit_isExactOnAPlan() throws Exception {
        planCategory(floor, "Floor", CategoryLookupDTO.builder().addOns(List.of(
                CategoryLookupDTO.AddOn.builder().id(parking).name("Parking").price(new BigDecimal("2.00"))
                        .maxQuantity(3).build())));
        String withParking = "{\"categoryId\":\"" + floor + "\",\"addOnIds\":[\"" + parking + "\"]}";

        List<MvcResult> results = burst(8, i -> book("+26377400" + String.format("%04d", i), withParking));

        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 201)).hasSize(3);
        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 409)).hasSize(5);
        assertThat(floorStock()).as("a refused booking holds nothing").containsEntry("held", 3);
    }

    @Test
    void aPromoCodesUses_areExactOnAPlan() throws Exception {
        jdbc.update("""
                INSERT INTO promo_codes (id, event_id, code, discount_type, discount_value, max_uses, active,
                                         created_at)
                VALUES (?, ?, 'SEATS10', 'PERCENT', 10, 2, TRUE, now())""", UUID.randomUUID(), eventId);

        List<MvcResult> results = burst(6, i -> book("+26377500" + String.format("%04d", i),
                tickets(general, null, 1), "SEATS10"));

        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 201)).hasSize(2);
        assertThat(claims("HELD")).hasSize(2);
    }

    @Test
    void assignedNumbers_areGivenToSeatedTicketsAtPayment() throws Exception {
        jdbc.update("""
                INSERT INTO category_number_series (category_id, event_id, label, prefix, start_value, padding,
                                                    created_at, updated_at)
                VALUES (?, ?, 'Bib', 'T', 1, 3, now(), now())""", general, eventId);
        UUID booking = bookingId(book("+263771234567", tickets(general, null, 2)));

        bookingService.confirmBooking(booking, null);

        assertThat(jdbc.queryForList("SELECT assigned_number FROM booking_items WHERE booking_id = ? "
                + "ORDER BY seat_number", String.class, booking)).containsExactly("T001", "T002");
    }

    // ------------------------------------------------------------ named seats (PR 2)

    private static String seat(UUID category, String seatKey) {
        return "{\"categoryId\":\"" + category + "\",\"seatKey\":\"" + seatKey + "\"}";
    }

    @Test
    void namedSeats_areSoldExactly_asTheMapSpellsThem() throws Exception {
        UUID booking = bookingId(book("+263771234567",
                seat(general, "n1:a:7") + "," + seat(vip, "vip:t2") + "," + tickets(general, null, 1)));

        assertThat(seatKeys(booking)).containsExactly("N1:A:7", "VIP:T2", "N1:A:1");
        assertThat(claims("HELD")).containsExactly("N1:A:1", "N1:A:7", "VIP:T2");
    }

    @Test
    void aSeatSomeoneHolds_is409SeatTaken_withFreeSeatsNearby_andNothingHeld() throws Exception {
        bookingId(book("+263771234567", seat(general, "N1:A:7")));

        MvcResult taken = book("+263771234568", seat(general, "N1:A:7") + "," + tickets(floor, null, 1));

        assertThat(taken.getResponse().getStatus()).isEqualTo(409);
        assertThat(errorCode(taken)).isEqualTo(SeatingSale.SEAT_TAKEN);
        JsonNode data = body(taken).path("data");
        assertThat(data.path("seatKey").asText()).isEqualTo("N1:A:7");
        assertThat(data.path("nearby")).extracting(JsonNode::asText)
                .containsExactly("N1:A:6", "N1:A:8", "N1:A:9", "N1:A:4", "N1:A:10");
        assertThat(claims("HELD")).containsExactly("N1:A:7");
        assertThat(floorStock()).containsEntry("held", 0);
    }

    @Test
    void aSeatThePlanDoesNotSellThatWay_isRefused() throws Exception {
        for (String body : List.of(
                seat(general, "N1:A:5"),                      // a crew seat
                seat(general, "VIP:T1"),                      // another type's unit
                seat(general, "N1:B:1"),                      // a row the type's block doesn't sell
                seat(general, "N1:A:2") + "," + seat(general, "n1:a:2"), // twice
                "{\"categoryId\":\"" + general + "\",\"sectionCode\":\"F\",\"seatKey\":\"N1:A:2\"}")) {
            MvcResult refused = book("+263771234567", body);
            assertThat(refused.getResponse().getStatus()).as(body).isEqualTo(400);
            assertThat(errorCode(refused)).as(body).isIn(SeatingSale.SEAT_NOT_ON_SALE,
                    SeatingSale.SECTION_NOT_ON_SALE);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE event_id = ?", Integer.class, eventId))
                .isZero();

        UUID otherEvent = UUID.randomUUID();
        UUID otherType = UUID.randomUUID();
        when(seatServiceClient.getCategory(otherType)).thenReturn(ApiResult.ok(CategoryLookupDTO.builder()
                .seatCategoryId(otherType).eventId(otherEvent).name("General").price(new BigDecimal("10.00"))
                .totalSeats(10).build()));
        MvcResult noPlan = mvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"+263771234567","seats":[%s]}
                """.formatted(otherEvent, seat(otherType, "N1:A:1")))).andReturn();
        assertThat(noPlan.getResponse().getStatus()).isEqualTo(400);
        assertThat(errorCode(noPlan)).isEqualTo(SeatingSale.SEAT_NOT_ON_SALE);
    }

    @Test
    void aRaceForOneNamedSeat_hasOneWinner() throws Exception {
        List<MvcResult> results = burst(10, i -> book("+26377600" + String.format("%04d", i),
                seat(general, "N1:A:9")));

        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 201)).hasSize(1);
        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 409)).hasSize(9);
        assertThat(claims("HELD")).containsExactly("N1:A:9");
    }

    // ------------------------------------------------------------ the public map and availability (TIC-41)

    @Test
    void thePublicReads_needNoSignIn_showTakenSeats_andAreCachedBriefly() throws Exception {
        when(seatServiceClient.categoriesForEvent(eventId)).thenReturn(ApiResult.ok(List.of(
                CategoryLookupDTO.builder().seatCategoryId(floor).name("Floor").currentPrice(new BigDecimal("25.00"))
                        .build(),
                CategoryLookupDTO.builder().seatCategoryId(general).name("General")
                        .currentPrice(new BigDecimal("10.00")).build(),
                CategoryLookupDTO.builder().seatCategoryId(vip).name("VIP").currentPrice(new BigDecimal("10.00"))
                        .build())));
        bookingId(book("+263771234567", tickets(general, null, 2)));
        UUID paid = bookingId(book("+263771234568", tickets(vip, null, 2)));
        bookingService.confirmBooking(paid, null);

        MvcResult availability = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/seating-plans/events/" + eventId + "/availability")).andReturn();
        assertThat(availability.getResponse().getStatus()).isEqualTo(200);
        assertThat(availability.getResponse().getHeader("Cache-Control")).contains("max-age=5").contains("public");
        JsonNode data = body(availability).path("data");
        assertThat(data.path("pollSeconds").asInt()).isEqualTo(SeatingPublicView.POLL_SECONDS);
        JsonNode blocks = data.path("blocks");
        assertThat(blocks.get(0).path("level").asText()).isEqualTo("AVAILABLE");
        assertThat(blocks.get(0).has("held")).as("a count block shows no seats").isFalse();
        assertThat(blocks.get(1).path("held")).extracting(JsonNode::asText).containsExactly("N1:A:1", "N1:A:2");
        assertThat(blocks.get(2).path("sold")).extracting(JsonNode::asText).containsExactly("VIP:T1", "VIP:T2");
        assertThat(blocks.get(2).path("level").asText()).isEqualTo("SOLD_OUT");
        assertThat(blocks.get(0).path("currentPrice").decimalValue()).isEqualByComparingTo("25.00");

        MvcResult plan = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/seating-plans/events/" + eventId + "/public")).andReturn();
        assertThat(plan.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(plan).path("data").path("mapPath").asText())
                .isEqualTo("/seating-layouts/approved/" + SeatingMaps.VERSION);
        assertThat(body(plan).path("data").path("blocks")).extracting(b -> b.path("ticketType").asText())
                .containsExactly("Floor", "General", "VIP");

        MvcResult noPlan = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/seating-plans/events/" + UUID.randomUUID() + "/availability")).andReturn();
        assertThat(noPlan.getResponse().getStatus()).isEqualTo(404);
        MvcResult organizerRead = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/seating-plans/events/" + eventId)).andReturn();
        assertThat(organizerRead.getResponse().getStatus()).as("the organizer's read still needs a session")
                .isEqualTo(401);
    }

    // ------------------------------------------------------------ helpers

    private static com.innbucks.bookingservice.dto.AvailabilityResponseDTO released() {
        var released = new com.innbucks.bookingservice.dto.AvailabilityResponseDTO();
        released.setAvailableTickets(100);
        return released;
    }

    private void claimElsewhere(String place) {
        UUID block = jdbc.queryForObject("""
                SELECT b.id FROM seating_plan_blocks b JOIN seating_plans p ON p.id = b.plan_id
                WHERE p.event_id = ? AND b.section_code = 'N1'""", UUID.class, eventId);
        jdbc.update("""
                INSERT INTO seating_claims (id, event_id, place_key, block_id, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'BLOCKED', now(), now())""", UUID.randomUUID(), eventId, place, block);
    }

    @FunctionalInterface
    private interface Call {
        MvcResult run(int i) throws Exception;
    }

    private List<MvcResult> burst(int n, Call call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(n, 12));
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < n; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.run(index);
                }));
            }
            start.countDown();
            List<MvcResult> out = new ArrayList<>();
            for (Future<MvcResult> f : futures) {
                out.add(f.get(60, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }
}
