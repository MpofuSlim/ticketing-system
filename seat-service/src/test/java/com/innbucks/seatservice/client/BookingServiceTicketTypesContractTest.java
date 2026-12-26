package com.innbucks.seatservice.client;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.innbucks.seatservice.client.BookingServiceClient.TicketTypeBookings;
import com.innbucks.seatservice.client.BookingServiceClient.TicketTypeBookings.Revenue;
import com.innbucks.seatservice.config.PooledHttpClient;
import com.innbucks.seatservice.config.PooledHttpClientProperties;
import com.innbucks.seatservice.config.UtcJsonTimeConfig;
import com.innbucks.seatservice.dto.CategoryBookingDTO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

/** What is asked of booking-service for an event's analytics, and every shape it answers with. */
class BookingServiceTicketTypesContractTest {

    private static final UUID EVENT = UUID.fromString("3fa85f64-5717-4562-b3fc-2c963f66afa6");
    private static final String PATH = "/bookings/by-event/" + EVENT + "/ticket-types?page=2&size=20";
    private static final ObjectMapper JSON = new ObjectMapper()
            .registerModule(new UtcJsonTimeConfig().utcLocalDateTimeModule())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static WireMockServer booking;
    private static PooledHttpClient pool;

    @BeforeAll
    static void start() {
        booking = new WireMockServer(wireMockConfig().dynamicPort());
        booking.start();
        pool = new PooledHttpClient(new PooledHttpClientProperties());
    }

    @AfterAll
    static void stop() {
        pool.close();
        booking.stop();
    }

    @AfterEach
    void reset() {
        booking.resetAll();
    }

    private static BookingServiceClient client(String baseUrl) {
        return new BookingServiceClient(RestClient.builder(), baseUrl, 2000, 15000, "internal", JSON, pool);
    }

    private static BookingServiceClient client() {
        return client("http://localhost:" + booking.port());
    }

    @Test
    void theTicketTypes_areAskedForWithTheCallersOwnSession_andRead() {
        booking.stubFor(get(urlEqualTo(PATH)).willReturn(okJson("""
                { "code": "200 OK", "message": "Ticket types", "data": [ {
                    "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11", "tickets": 120, "pendingTickets": 4,
                    "paidTickets": 100, "cancelledTickets": 16, "pendingPlaces": 4, "paidPlaces": 98,
                    "lastBookedAt": "2026-05-02T17:45:00+02:00", "aFieldAddedLater": true,
                    "revenue": [
                      { "currency": "USD", "pendingTickets": 4, "paidTickets": 96, "pending": 400.00, "paid": 9400.00 },
                      { "currency": "ZWG", "pendingTickets": 0, "paidTickets": 4, "pending": 0, "paid": 10720.00 } ],
                    "items": [ { "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678", "customerName": "Alice Moyo",
                      "userEmail": "alice@example.com", "status": "CONFIRMED", "ticketNumber": "20260502-*****-**C6R",
                      "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11", "priceAtBooking": 100.00,
                      "currency": "USD", "bookedAt": "2026-05-02T17:45:00+02:00" } ]
                  }, { "categoryId": "9e2c5b4f-2d1f-4a28-8b1c-2e5c8a7b6d22", "tickets": 1, "cancelledTickets": 1 } ] }
                """)));

        List<TicketTypeBookings> types = client().fetchTicketTypes(EVENT, 2, 20, "Bearer organizer").orElseThrow();

        assertThat(types).hasSize(2);
        TicketTypeBookings vip = types.get(0);
        assertThat(vip.categoryId()).isEqualTo(UUID.fromString("8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11"));
        assertThat(List.of(vip.tickets(), vip.pendingTickets(), vip.paidTickets(), vip.cancelledTickets(),
                vip.pendingPlaces(), vip.paidPlaces())).containsExactly(120L, 4L, 100L, 16L, 4L, 98L);
        assertThat(vip.lastBookedAt()).isEqualTo(LocalDateTime.of(2026, 5, 2, 15, 45));
        assertThat(vip.revenue()).containsExactly(
                new Revenue("USD", 4, 96, new BigDecimal("400.00"), new BigDecimal("9400.00")),
                new Revenue("ZWG", 0, 4, BigDecimal.ZERO, new BigDecimal("10720.00")));
        assertThat(vip.items()).singleElement().satisfies(t -> {
            assertThat(t.getUserEmail()).isEqualTo("alice@example.com");
            assertThat(t.getStatus()).isEqualTo(CategoryBookingDTO.BookingStatus.CONFIRMED);
            assertThat(t.getBookedAt()).isEqualTo(LocalDateTime.of(2026, 5, 2, 15, 45));
        });
        // What it leaves out is none.
        assertThat(types.get(1).revenue()).isEmpty();
        assertThat(types.get(1).items()).isEmpty();
        booking.verify(1, getRequestedFor(urlEqualTo(PATH)).withHeader("Authorization", equalTo("Bearer organizer"))
                .withHeader("X-Internal-Token", absent()));
    }

    @Test
    void anEventNobodyBooked_isAnAnswer() {
        booking.stubFor(get(anyUrl()).willReturn(okJson("""
                { "code": "200 OK", "message": "Ticket types", "data": [] }
                """)));

        assertThat(client().fetchTicketTypes(EVENT, 0, 20, " ")).contains(List.of());
        booking.verify(1, getRequestedFor(anyUrl()).withHeader("Authorization", absent()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "403 | { \"code\": \"403 FORBIDDEN\", \"message\": \"Forbidden\", \"data\": null }",
            "404 | { \"code\": \"404 NOT_FOUND\", \"message\": \"Not found\", \"data\": null }",
            "500 | { \"code\": \"500 INTERNAL_SERVER_ERROR\", \"message\": \"Something went wrong\", \"data\": null }",
            "200 | { \"code\": \"200 OK\", \"message\": \"Ticket types\", \"data\": null }",
            "200 | { \"code\": \"200 OK\", \"message\": \"Ticket types\", \"data\": [ { \"tickets\": 3 },",
            "200 | <html>down for maintenance</html>",
            "200 | ''"})
    void anythingElse_isNoAnswer_neverAnEventWithNoBookings(int status, String body) {
        booking.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody(body)));

        assertThat(client().fetchTicketTypes(EVENT, 0, 20, "Bearer organizer")).isEmpty();
    }

    @Test
    void aBookingServiceThatIsDown_isNoAnswer() {
        assertThat(client("http://localhost:1").fetchTicketTypes(EVENT, 0, 20, "Bearer organizer")).isEmpty();
    }
}
