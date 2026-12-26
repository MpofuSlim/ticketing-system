package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.EventLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.dto.SellerAccessDTO;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The same request sent twice with one Idempotency-Key, through the real filter
 * chain against Postgres: one booking, and the answer the first one gave, for
 * everybody who books or sells. What the key keeps is only which booking it
 * made, so the second answer is built from the booking.
 */
class RetriedBookingPostgresIT extends BookingStockPostgresTestBase {

    private final UUID eventId = UUID.randomUUID();
    private final UUID vip = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();
    private final UUID organizer = UUID.randomUUID();
    private final UUID agent = UUID.randomUUID();
    private final String key = UUID.randomUUID().toString();

    @BeforeEach
    void setUp() {
        category(eventId, vip, "VIP", 100);
        category(eventId, general, "General", 100);
        when(eventServiceClient.salesWindow(eq(eventId), any())).thenReturn(ApiResult.ok("Sales window resolved",
                EventSalesWindowDTO.builder().eventId(eventId).status(EventSalesWindowDTO.ON_SALE)
                        .tenantUserUuid(organizer).build()));
        when(eventServiceClient.getEventInternal(eq(eventId), any())).thenReturn(ApiResult.ok(
                EventLookupDTO.builder().eventId(eventId).tenantUserUuid(organizer).title("Jazz on the Lawn")
                        .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(30)).build()));
        when(eventServiceClient.sellerAccess(any(), any(), any())).thenAnswer(call -> ApiResult.ok("Seller access",
                SellerAccessDTO.builder().allowed(agent.equals(call.getArgument(0))).agentId(UUID.randomUUID())
                        .organizerUuid(organizer).displayName("Tendai Moyo")
                        .commissionPercent(new BigDecimal("5.00")).build()));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE event_id = ?)",
                eventId);
        jdbc.update("DELETE FROM bookings WHERE event_id = ?", eventId);
        deleteSeeded();
    }

    private MockHttpServletRequestBuilder request(String path, String paymentMethod) {
        return post(path).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"+263771234567",
                 "userEmail":"rufaro@example.com",%s
                 "seats":[{"categoryId":"%s","attendee":{"fullName":"Alice Moyo","phoneNumber":"+263771000001"}},
                          {"categoryId":"%s"},
                          {"categoryId":"%s","attendee":{"fullName":"Bob Moyo"}}]}
                """.formatted(eventId, paymentMethod == null ? "" : "\"paymentMethod\":\"" + paymentMethod + "\",",
                vip, general, vip));
    }

    private MockHttpServletRequestBuilder asGuest() {
        return request("/bookings", null).header("X-Real-IP", "203.0.113.9");
    }

    private MockHttpServletRequestBuilder asCustomer() {
        return request("/bookings", null).header("Authorization", bearer("+263771234567", List.of("CUSTOMER"),
                Map.of("phoneNumber", "+263771234567", "phoneProof", true, "userUuid", UUID.randomUUID().toString())));
    }

    private MockHttpServletRequestBuilder asOrganizer(String paymentMethod) {
        return request("/bookings/box-office", paymentMethod).header("Authorization",
                bearer("organizer@example.com", List.of("EVENT_ORGANIZER"),
                        Map.of("organizerUuid", organizer.toString(), "userUuid", organizer.toString())));
    }

    private MockHttpServletRequestBuilder asAgent(String paymentMethod) {
        return request("/bookings/box-office", paymentMethod).header("Authorization",
                bearer("+263772000111", List.of("CUSTOMER"),
                        Map.of("userUuid", agent.toString(), "phoneNumber", "+263772000111")));
    }

    private String answer(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    /** When the row was last written is the one thing an answer says that the next one may say differently. */
    private static String withoutItsLastChange(String answer) {
        return answer.replaceAll("\"updatedAt\":(null|\"[^\"]*\")", "\"updatedAt\":-");
    }

    private String sentTwice(MockHttpServletRequestBuilder first, MockHttpServletRequestBuilder second)
            throws Exception {
        String made = answer(first);
        assertThat(withoutItsLastChange(answer(second))).isEqualTo(withoutItsLastChange(made));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE event_id = ?", Integer.class, eventId))
                .isEqualTo(1);
        assertThat(remaining(vip)).isEqualTo(98);
        assertThat(remaining(general)).isEqualTo(99);
        return made;
    }

    @Test
    void aGuest() throws Exception {
        String made = sentTwice(asGuest(), asGuest());
        assertThat(JsonPath.<String>read(made, "$.message")).isEqualTo("Booking created successfully");
        assertThat(JsonPath.<String>read(made, "$.data.viewToken")).hasSize(32);
        assertThat(JsonPath.<List<String>>read(made, "$.data.items[*].qrCode")).hasSize(3).doesNotContainNull();
    }

    @Test
    void aSignedInCustomer() throws Exception {
        sentTwice(asCustomer(), asCustomer());
    }

    @Test
    void theOrganizersCashSale() throws Exception {
        assertThat(JsonPath.<String>read(sentTwice(asOrganizer("CASH"), asOrganizer("CASH")), "$.message"))
                .isEqualTo("Cash sale recorded");
    }

    @Test
    void theOrganizersOnlineSale() throws Exception {
        assertThat(JsonPath.<String>read(sentTwice(asOrganizer("ONLINE"), asOrganizer("ONLINE")), "$.message"))
                .isEqualTo("Sale created, awaiting payment");
    }

    /** An agent never holds what opens the buyer's tickets, the second time either (sentTwice compares the two). */
    @Test
    void anAgentsCashSale() throws Exception {
        String cash = sentTwice(asAgent("CASH"), asAgent("CASH"));
        assertThat(JsonPath.<Object>read(cash, "$.data.id")).isNull();
        holdsNoTicket(cash);
    }

    @Test
    void anAgentsOnlineSale() throws Exception {
        String online = sentTwice(asAgent("ONLINE"), asAgent("ONLINE"));
        assertThat(JsonPath.<String>read(online, "$.data.id")).as("POST /payments needs it").isNotNull();
        holdsNoTicket(online);
    }

    private void holdsNoTicket(String answer) {
        List<String> tickets = jdbc.queryForList("SELECT i.ticket_number FROM booking_items i "
                + "JOIN bookings b ON b.id = i.booking_id WHERE b.event_id = ?", String.class, eventId);
        assertThat(tickets).hasSize(3);
        assertThat(answer).doesNotContain(tickets).doesNotContain("viewToken\":\"", "bookingItemId\":\"");
        assertThat(JsonPath.<List<Object>>read(answer, "$.data.items[?(@.qrCode != null)]")).isEmpty();
    }

    /** Sent again later, the answer is the same booking as it now is. */
    @Test
    void aBookingPaidMeanwhile_isAnsweredAsPaid() throws Exception {
        String made = answer(asGuest());
        String id = JsonPath.read(made, "$.data.id");
        mvc.perform(patch("/bookings/internal/" + id + "/confirm").header("X-Internal-Token", internalToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"paymentRail\":\"ECOCASH\"}"))
                .andExpect(status().isOk());

        String again = answer(asGuest());
        assertThat(JsonPath.<String>read(again, "$.data.id")).isEqualTo(id);
        assertThat(JsonPath.<String>read(again, "$.data.status")).isEqualTo("CONFIRMED");
        assertThat(JsonPath.<List<String>>read(again, "$.data.items[*].ticketNumber"))
                .isEqualTo(JsonPath.<List<String>>read(made, "$.data.items[*].ticketNumber"));
    }

    @Test
    void aRefusedRequest_givesItsKeyBack_soItCanBeSentAgain() throws Exception {
        jdbc.update("UPDATE category_inventory SET remaining = 0 WHERE category_id = ?", general);
        mvc.perform(asGuest()).andExpect(status().isConflict());
        jdbc.update("UPDATE category_inventory SET remaining = 100 WHERE category_id = ?", general);
        sentTwice(asGuest(), asGuest());
    }
}
