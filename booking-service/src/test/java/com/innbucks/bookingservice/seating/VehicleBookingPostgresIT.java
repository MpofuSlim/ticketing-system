package com.innbucks.bookingservice.seating;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.ApprovedLayoutDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Booking a bus seat on a published plan (TIC-74) against real Postgres: the
 * minibus of {@link VehicleSeatingTest#minibus()}, its whole lower deck sold as
 * one ticket type. Best available seats a pair side by side, never across the
 * aisle; a named seat is read in any case; a taken one suggests the seats
 * nearest it in the grid; and every ticket keeps the label it prints.
 */
class VehicleBookingPostgresIT extends BookingStockPostgresTestBase {

    private static final UUID VERSION = UUID.fromString("2d3e4f5a-6b7c-4d8e-9f0a-1b2c3d4e5f6a");

    @Autowired private SeatingPlanService plans;
    @MockitoBean private SeatingMapClient seatingMapClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final UUID eventId = UUID.randomUUID();
    private final UUID adult = UUID.randomUUID();

    @BeforeEach
    void aPublishedPlanOnTheMinibus() {
        when(seatingMapClient.approved(VERSION)).thenReturn(ApiResult.ok("Version retrieved",
                ApprovedLayoutDTO.builder().versionId(VERSION).status("APPROVED").schemaVersion(1)
                        .content(VehicleSeatingTest.minibus()).build()));
        when(seatServiceClient.getCategory(adult)).thenReturn(ApiResult.ok(CategoryLookupDTO.builder()
                .seatCategoryId(adult).eventId(eventId).name("Adult").price(new BigDecimal("15.00")).totalSeats(1)
                .build()));
        SeatingMap map = SeatingMap.of(VERSION, VehicleSeatingTest.minibus());
        plans.save(eventId, null, new PlanRequest(VERSION, List.of(
                        new PlanRequest.Block(adult, PlanBlockKind.SECTION, "L", null, null, null, null))),
                map, Set.of(adult), "operator@example.com");
        plans.publish(eventId, Map.of(adult, "Adult"), null, "operator@example.com");
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM seating_claims WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM seating_count_stock WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM seating_plans WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE event_id = ?)",
                eventId);
        jdbc.update("DELETE FROM bookings WHERE event_id = ?", eventId);
        releaseTheSweepLock();
        deleteSeeded();
    }

    private MvcResult book(String phone, String seatsJson) throws Exception {
        return mvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"%s","seats":[%s]}
                """.formatted(eventId, phone, seatsJson))).andReturn();
    }

    private String ticket() {
        return "{\"categoryId\":\"" + adult + "\"}";
    }

    private String seat(String key) {
        return "{\"categoryId\":\"" + adult + "\",\"seatKey\":\"" + key + "\"}";
    }

    private JsonNode body(MvcResult r) throws Exception {
        return objectMapper.readTree(r.getResponse().getContentAsString());
    }

    private UUID bookingId(MvcResult r) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(201);
        return UUID.fromString(body(r).path("data").path("id").asText());
    }

    private List<String> placed(UUID booking) {
        return jdbc.queryForList("SELECT seat_key || '|' || seat_label FROM booking_items WHERE booking_id = ? "
                + "ORDER BY seat_number", String.class, booking);
    }

    @Test
    void aPair_sitsSideBySide_andEachTicketPrintsItsSeat() throws Exception {
        MvcResult first = book("+263771234567", ticket() + "," + ticket());
        UUID booking = bookingId(first);

        assertThat(placed(booking)).containsExactly("L:1|Seat 1", "L:2|Seat 2");
        assertThat(body(first).path("data").path("items")).extracting(i -> i.path("seatLabel").asText())
                .containsExactly("Seat 1", "Seat 2");

        // The next pair: 3 and 4, together on the other side of the aisle.
        UUID second = bookingId(book("+263771234568", ticket() + "," + ticket()));
        assertThat(placed(second)).containsExactly("L:3|Seat 3", "L:4|Seat 4");
    }

    @Test
    void aNamedSeat_isReadInAnyCase_andATakenOneSuggestsTheNearestSeats() throws Exception {
        UUID booking = bookingId(book("+263771234567", seat("l:9a")));
        assertThat(placed(booking)).containsExactly("L:9A|Seat 9A");

        MvcResult taken = book("+263771234568", seat("L:9A"));
        assertThat(taken.getResponse().getStatus()).isEqualTo(409);
        JsonNode data = body(taken).path("data");
        assertThat(data.path("errorCode").asText()).isEqualTo(SeatingSale.SEAT_TAKEN);
        assertThat(data.path("nearby")).extracting(JsonNode::asText)
                .containsExactly("L:10", "L:11", "L:12", "L:5", "L:6");
    }

    @Test
    void theCrewSeat_isNeverSold() throws Exception {
        MvcResult refused = book("+263771234567", seat("L:8"));
        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(refused).path("data").path("errorCode").asText()).isEqualTo(SeatingSale.SEAT_NOT_ON_SALE);
    }
}
