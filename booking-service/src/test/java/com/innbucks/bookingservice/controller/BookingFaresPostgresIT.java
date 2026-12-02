package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Fares (TIC-75) through the real filter chain and Postgres: a child pays the
 * fare's price, an infant on a lap pays nothing and takes no place in the
 * stock, the booking-level infant rule, the refusals, and a cancellation that
 * gives back only the places that were taken.
 */
class BookingFaresPostgresIT extends BookingStockPostgresTestBase {

    private final UUID eventId = UUID.randomUUID();
    private final UUID bus = UUID.randomUUID();
    private final UUID organizer = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        category(eventId, bus, "Standard", 10);
        when(seatServiceClient.getCategory(bus)).thenReturn(ApiResult.ok(CategoryLookupDTO.builder()
                .seatCategoryId(bus).eventId(eventId).name("Standard").price(new BigDecimal("20.00")).totalSeats(10)
                .fares(List.of(
                        CategoryLookupDTO.Fare.builder().fareType("CHILD").name("Child").priceMode("PERCENT")
                                .percent(50).build(),
                        CategoryLookupDTO.Fare.builder().fareType("CONCESSION").name("Pensioner")
                                .priceMode("FIXED").amount(new BigDecimal("12.00")).build(),
                        CategoryLookupDTO.Fare.builder().fareType("INFANT").name("Infant on a lap").build()))
                .build()));
        when(eventServiceClient.salesWindow(eq(eventId), any())).thenReturn(ApiResult.ok("Sales window resolved",
                EventSalesWindowDTO.builder().eventId(eventId).status(EventSalesWindowDTO.ON_SALE)
                        .tenantUserUuid(organizer).build()));
        when(eventServiceClient.getEventInternal(eq(eventId), any())).thenReturn(ApiResult.ok(
                EventLookupDTO.builder().eventId(eventId).tenantUserUuid(organizer).title("Harare to Bulawayo")
                        .build()));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE event_id = ?)",
                eventId);
        jdbc.update("DELETE FROM bookings WHERE event_id = ?", eventId);
        deleteSeeded();
    }

    private String buyer() {
        return bearer("buyer@example.com", List.of("CUSTOMER"), java.util.Map.of());
    }

    private ResultActions book(String seats) throws Exception {
        return mvc.perform(post("/bookings").header("Authorization", buyer())
                .contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"+263771234567","seats":%s}
                """.formatted(eventId, seats)));
    }

    private String ticket(String fareType) {
        return fareType == null ? "{\"categoryId\":\"" + bus + "\"}"
                : "{\"categoryId\":\"" + bus + "\",\"fareType\":\"" + fareType + "\"}";
    }

    @Test
    void anAdultAChildAndAnInfant_payTheirFares_andTheInfantTakesNoPlace() throws Exception {
        String created = book("[" + ticket(null) + "," + ticket("child") + "," + ticket("INFANT") + ","
                + ticket("CONCESSION") + "]")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalAmount").value(42.00))
                .andExpect(jsonPath("$.data.items[0].priceAtBooking").value(20.00))
                .andExpect(jsonPath("$.data.items[0].fareType").doesNotExist())
                .andExpect(jsonPath("$.data.items[1].priceAtBooking").value(10.00))
                .andExpect(jsonPath("$.data.items[1].fareType").value("CHILD"))
                .andExpect(jsonPath("$.data.items[1].fareName").value("Child"))
                .andExpect(jsonPath("$.data.items[2].priceAtBooking").value(0.00))
                .andExpect(jsonPath("$.data.items[2].fareName").value("Infant on a lap"))
                .andExpect(jsonPath("$.data.items[3].priceAtBooking").value(12.00))
                .andReturn().getResponse().getContentAsString();
        UUID bookingId = UUID.fromString(JsonPath.read(created, "$.data.id"));

        // Three places claimed, not four: the infant sits on a lap.
        assertThat(remaining(bus)).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_items WHERE booking_id = ? AND takes_place",
                Integer.class, bookingId)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_items WHERE booking_id = ?",
                Integer.class, bookingId)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT row_label FROM booking_items WHERE booking_id = ? AND NOT takes_place",
                String.class, bookingId)).isEqualTo("LAP");

        // The live count event-service reads counts places only.
        mvc.perform(get("/bookings/internal/active-counts").param("eventIds", eventId.toString())
                        .header("X-Internal-Token", internalToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].count").value(3));

        // Cancelling gives back the three places, never a fourth.
        mvc.perform(patch("/bookings/" + bookingId + "/cancel").header("Authorization", buyer()))
                .andExpect(status().isOk());
        assertThat(remaining(bus)).isEqualTo(10);
    }

    @Test
    void eachInfantNeedsAnotherTicket() throws Exception {
        book("[" + ticket("INFANT") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("INFANT_NEEDS_ADULT"))
                .andExpect(jsonPath("$.message").value(
                        "Each infant on a lap needs another ticket in the same booking: 1 infant, 0 other tickets."));
        book("[" + ticket(null) + "," + ticket("INFANT") + "," + ticket("INFANT") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(content().json(BookingController.EXAMPLE_INFANT_NEEDS_ADULT, JsonCompareMode.STRICT));
        assertThat(remaining(bus)).isEqualTo(10);
    }

    @Test
    void aFareTheTicketTypeDoesNotOffer_orAnUnknownOne_isRefusedBeforeAnythingIsHeld() throws Exception {
        when(seatServiceClient.getCategory(bus)).thenReturn(ApiResult.ok(CategoryLookupDTO.builder()
                .seatCategoryId(bus).eventId(eventId).name("Standard").price(new BigDecimal("20.00")).totalSeats(10)
                .build()));
        book("[" + ticket(null) + "," + ticket("CHILD") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(content().json(BookingController.EXAMPLE_FARES_INVALID, JsonCompareMode.STRICT));
        book("[" + ticket("CHILD") + "," + ticket("STUDENT") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("FARES_INVALID"))
                .andExpect(jsonPath("$.data.fares['seats[0].fareType']")
                        .value("This ticket type doesn't offer this fare."))
                .andExpect(jsonPath("$.data.fares['seats[1].fareType']")
                        .value("Unknown fare. Use CHILD, CONCESSION, DISABILITY or INFANT."));
        assertThat(remaining(bus)).isEqualTo(10);
    }

    @Test
    void theDatabaseKeepsAnInfantOffThePlaces_andAStandardTicketOnThem() throws Exception {
        String created = book("[" + ticket(null) + "]").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID bookingId = UUID.fromString(JsonPath.read(created, "$.data.id"));
        assertThatThrownBy(() -> jdbc.update("UPDATE booking_items SET fare_type = 'INFANT', fare_name = 'Infant' "
                + "WHERE booking_id = ?", bookingId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE booking_items SET takes_place = FALSE WHERE booking_id = ?",
                bookingId)).isInstanceOf(DataIntegrityViolationException.class);
    }
}
