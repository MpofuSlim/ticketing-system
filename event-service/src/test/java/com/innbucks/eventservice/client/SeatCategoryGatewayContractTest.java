package com.innbucks.eventservice.client;

import com.innbucks.eventservice.cache.ReadCacheConfig;
import com.innbucks.eventservice.cache.ReadCacheProperties;
import com.innbucks.eventservice.config.PooledHttpClientProperties;
import com.innbucks.eventservice.config.PooledHttpClient;
import com.innbucks.eventservice.config.HttpClientConfig;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.innbucks.eventservice.dto.EventPriceTierDTO;
import com.innbucks.eventservice.dto.EventSeatCategoryResponseDTO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Contract test for {@link SeatCategoryGateway} — the client that pulls
 * seat-category metadata from seat-service to enrich event responses.
 *
 * <p>This test pins the wire shape we consume: seat-service wraps every
 * payload in its {@code ApiResult&lt;T&gt;} envelope ({@code code/message/data}).
 * Earlier the gateway deserialised the body straight into a bare array and
 * every call fell through to the breaker fallback with an empty list — no
 * seat-category details ever reached the FE. A contract test pinning the
 * envelope shape is what surfaces that kind of regression at PR time.
 */
class SeatCategoryGatewayContractTest {

    /** The production transport: the module's shared pool (CLAUDE.md, "Outbound HTTP clients are pooled"). */
    private static final PooledHttpClient POOL = new PooledHttpClient(new PooledHttpClientProperties());

    private static WireMockServer wireMock;
    private static SeatCategoryGateway gateway;

    @BeforeAll
    static void start() {
        wireMock = new WireMockServer(wireMockConfig().dynamicPort());
        wireMock.start();
        gateway = new SeatCategoryGateway(
                restTemplate(),
                passThroughBreakerFactory(),
                "http://localhost:" + wireMock.port());
    }

    @AfterAll
    static void stop() {
        if (wireMock != null) wireMock.stop();
    }

    @AfterEach
    void reset() {
        wireMock.resetAll();
    }

    /** The production RestTemplate (minus the load balancer) on the shared pool. */
    private static RestTemplate restTemplate() {
        return new HttpClientConfig().restTemplate(500, 2000, POOL);
    }

    @Test
    @DisplayName("200 ApiResult envelope: unwraps .data into categories, copies prices into sections")
    void happyPath_unwrapsEnvelopeAndMapsSections() {
        UUID eventId = UUID.randomUUID();
        wireMock.stubFor(get(urlPathEqualTo("/seat-categories"))
                .withQueryParam("eventId", equalTo(eventId.toString()))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "code": "200 OK",
                                  "message": "Categories retrieved successfully",
                                  "data": [
                                    {
                                      "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                      "eventId": "%s",
                                      "name": "VIP",
                                      "description": "Front rows",
                                      "price": 100.00,
                                      "availableSeats": 50,
                                      "sections": [
                                        { "section": "A", "seatCount": 25 },
                                        { "section": "B", "seatCount": 25 }
                                      ]
                                    }
                                  ]
                                }
                                """.formatted(eventId))));

        List<EventSeatCategoryResponseDTO> out = gateway.fetchForEvent(eventId);

        assertEquals(1, out.size());
        EventSeatCategoryResponseDTO vip = out.get(0);
        assertEquals("VIP", vip.getName());
        assertEquals("Front rows", vip.getDescription());
        assertEquals(new BigDecimal("100.00"), vip.getCategoryPrice());
        assertEquals(2, vip.getSections().size());
        assertEquals("A", vip.getSections().get(0).getSection());
        assertEquals(25, vip.getSections().get(0).getSeatCount());
        assertEquals(new BigDecimal("100.00"), vip.getSections().get(0).getPrice());

        wireMock.verify(getRequestedFor(urlPathEqualTo("/seat-categories"))
                .withQueryParam("eventId", equalTo(eventId.toString())));
    }

    @Test
    @DisplayName("200 with data:[] → empty list (event still serves, just no categories)")
    void emptyData_returnsEmpty() {
        UUID eventId = UUID.randomUUID();
        wireMock.stubFor(get(urlPathEqualTo("/seat-categories"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"code\":\"200 OK\",\"message\":\"ok\",\"data\":[]}")));

        assertTrue(gateway.fetchForEvent(eventId).isEmpty());
    }

    @Test
    @DisplayName("200 with data:null → empty list (defensive against an envelope with no payload)")
    void nullData_returnsEmpty() {
        UUID eventId = UUID.randomUUID();
        wireMock.stubFor(get(urlPathEqualTo("/seat-categories"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"code\":\"200 OK\",\"message\":\"ok\",\"data\":null}")));

        assertTrue(gateway.fetchForEvent(eventId).isEmpty());
    }

    @Test
    @DisplayName("seat-service 5xx → breaker fallback → empty list (event still serves)")
    void serverError_returnsEmpty() {
        wireMock.stubFor(get(urlPathEqualTo("/seat-categories"))
                .willReturn(aResponse().withStatus(503)));

        assertTrue(gateway.fetchForEvent(UUID.randomUUID()).isEmpty());
    }

    @Test
    @DisplayName("connect refused → breaker fallback → empty list (seat-service outage doesn't break listings)")
    void connectionRefused_returnsEmpty() throws Exception {
        int closedPort;
        try (ServerSocket s = new ServerSocket(0)) {
            closedPort = s.getLocalPort();
        }
        SeatCategoryGateway dead = new SeatCategoryGateway(
                restTemplate(),
                passThroughBreakerFactory(),
                "http://localhost:" + closedPort);

        assertTrue(dead.fetchForEvent(UUID.randomUUID()).isEmpty());
    }

    /** VIP 150.00: Early bird 100.00 (100 tickets, sold as given) until earlyEnds, then Phase 1 120.00. */
    private static void stubVipWithTiers(UUID eventId, String earlyEnds, long earlySold) {
        wireMock.stubFor(get(urlPathEqualTo("/seat-categories"))
                .withQueryParam("eventId", equalTo(eventId.toString()))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "code": "200 OK",
                                  "message": "Categories retrieved successfully",
                                  "data": [
                                    {
                                      "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                      "eventId": "%s",
                                      "name": "VIP",
                                      "description": "Front rows",
                                      "price": 150.00,
                                      "currentPrice": 100.00,
                                      "currentTierName": "Early bird",
                                      "priceTiers": [
                                        { "id": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "name": "Early bird", "price": 100.00,
                                          "endsAt": "%s", "quantity": 100, "sold": %d, "remaining": 0, "status": "ACTIVE" },
                                        { "id": "7d2f3e4a-5b6c-4d7e-9f8a-0b1c2d3e4f5a", "name": "Phase 1", "price": 120.00,
                                          "endsAt": "2026-09-20T23:59:59+02:00", "quantity": null, "sold": 0, "status": "UPCOMING" }
                                      ],
                                      "availableSeats": 50,
                                      "sections": [ { "section": "A", "seatCount": 25 } ]
                                    }
                                  ]
                                }
                                """.formatted(eventId, earlyEnds, earlySold))));
    }

    private static Clock fixedAt(String instant) {
        return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    private static List<EventPriceTierDTO.Status> statuses(EventSeatCategoryResponseDTO category) {
        return category.getPriceTiers().stream().map(EventPriceTierDTO::getStatus).toList();
    }

    @Test
    @DisplayName("First open tier is the current price; the full price stays categoryPrice")
    void priceTiers_firstOpenTier_isTheCurrentPrice() {
        UUID eventId = UUID.randomUUID();
        stubVipWithTiers(eventId, "2026-09-08T23:59:59+02:00", 37);
        gateway.setClock(fixedAt("2026-09-01T08:00:00Z"));

        EventSeatCategoryResponseDTO vip = gateway.fetchForEvent(eventId).get(0);

        assertEquals(new BigDecimal("150.00"), vip.getCategoryPrice());
        assertEquals(new BigDecimal("100.00"), vip.getCurrentPrice());
        assertEquals("Early bird", vip.getCurrentTierName());
        assertEquals(List.of(EventPriceTierDTO.Status.ACTIVE, EventPriceTierDTO.Status.UPCOMING), statuses(vip));
        assertEquals(63L, vip.getPriceTiers().get(0).getRemaining());
        assertEquals(LocalDateTime.of(2026, 9, 8, 21, 59, 59), vip.getPriceTiers().get(0).getEndsAt());
        assertEquals(new BigDecimal("150.00"), vip.getSections().get(0).getPrice());
    }

    @Test
    @DisplayName("A tier sold to its quantity or past its end hands over to the next, whatever seat-service's status said")
    void priceTiers_soldOutOrEnded_handOverToTheNext() {
        UUID eventId = UUID.randomUUID();
        stubVipWithTiers(eventId, "2026-09-08T23:59:59+02:00", 100);
        gateway.setClock(fixedAt("2026-09-01T08:00:00Z"));
        EventSeatCategoryResponseDTO soldOut = gateway.fetchForEvent(eventId).get(0);

        UUID other = UUID.randomUUID();
        stubVipWithTiers(other, "2026-09-08T21:59:59Z", 0);
        gateway.setClock(fixedAt("2026-09-08T21:59:59Z"));
        EventSeatCategoryResponseDTO ended = gateway.fetchForEvent(other).get(0);

        assertEquals(new BigDecimal("120.00"), soldOut.getCurrentPrice());
        assertEquals(List.of(EventPriceTierDTO.Status.SOLD_OUT, EventPriceTierDTO.Status.ACTIVE), statuses(soldOut));
        assertEquals(new BigDecimal("120.00"), ended.getCurrentPrice());
        assertEquals(EventPriceTierDTO.Status.ENDED, ended.getPriceTiers().get(0).getStatus());
    }

    @Test
    @DisplayName("A tier before its start is UPCOMING and not the price; it opens on time, with its cap shown")
    void priceTiers_beforeItsStart_isUpcoming() {
        UUID eventId = UUID.randomUUID();
        wireMock.stubFor(get(urlPathEqualTo("/seat-categories"))
                .withQueryParam("eventId", equalTo(eventId.toString()))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "code": "200 OK",
                                  "message": "Categories retrieved successfully",
                                  "data": [
                                    {
                                      "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                      "eventId": "%s",
                                      "name": "VIP",
                                      "price": 150.00,
                                      "priceTiers": [
                                        { "id": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "name": "Early bird", "price": 100.00,
                                          "startsAt": "2026-09-01T00:00:00+02:00", "endsAt": "2026-09-08T23:59:59+02:00",
                                          "quantity": 100, "maxPerCustomer": 4, "sold": 0 }
                                      ],
                                      "availableSeats": 50,
                                      "sections": []
                                    }
                                  ]
                                }
                                """.formatted(eventId))));

        gateway.setClock(fixedAt("2026-08-31T21:59:59Z"));
        EventSeatCategoryResponseDTO before = gateway.fetchForEvent(eventId).get(0);
        gateway.setClock(fixedAt("2026-08-31T22:00:00Z"));
        EventSeatCategoryResponseDTO opened = gateway.fetchForEvent(eventId).get(0);

        assertEquals(new BigDecimal("150.00"), before.getCurrentPrice());
        assertEquals(List.of(EventPriceTierDTO.Status.UPCOMING), statuses(before));
        assertEquals(LocalDateTime.of(2026, 8, 31, 22, 0), before.getPriceTiers().get(0).getStartsAt());
        assertEquals(4, before.getPriceTiers().get(0).getMaxPerCustomer());
        assertEquals(new BigDecimal("100.00"), opened.getCurrentPrice());
        assertEquals(List.of(EventPriceTierDTO.Status.ACTIVE), statuses(opened));
    }

    @Test
    @DisplayName("Unreadable tier end: that tier is dropped, the categories still render")
    void priceTiers_unreadableEnd_dropsOnlyThatTier() {
        UUID eventId = UUID.randomUUID();
        stubVipWithTiers(eventId, "next Tuesday", 0);
        gateway.setClock(fixedAt("2026-09-01T08:00:00Z"));

        EventSeatCategoryResponseDTO vip = gateway.fetchForEvent(eventId).get(0);

        assertEquals(List.of("Phase 1"),
                vip.getPriceTiers().stream().map(EventPriceTierDTO::getName).toList());
        assertEquals(new BigDecimal("120.00"), vip.getCurrentPrice());
        assertEquals("VIP", vip.getName());
    }

    @Test
    @DisplayName("A cached layout closes a tier on time without asking seat-service again")
    void cachedLayout_closesATierOnTime() {
        UUID eventId = UUID.randomUUID();
        stubVipWithTiers(eventId, "2026-09-08T23:59:59+02:00", 0);
        SeatCategoryGateway cached = new SeatCategoryGateway(restTemplate(), passThroughBreakerFactory(),
                "http://localhost:" + wireMock.port(),
                new ReadCacheConfig().readCacheManager(new ReadCacheProperties()));

        cached.setClock(fixedAt("2026-09-08T21:00:00Z"));
        BigDecimal during = cached.fetchForEvent(eventId).get(0).getCurrentPrice();
        cached.setClock(fixedAt("2026-09-08T22:00:00Z"));
        BigDecimal after = cached.fetchForEvent(eventId).get(0).getCurrentPrice();

        assertEquals(new BigDecimal("100.00"), during);
        assertEquals(new BigDecimal("120.00"), after);
        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/seat-categories")));
    }

    // --- the "from" price on list pages (GET /seat-categories/by-events) ---

    private static String category(UUID eventId, String name, String price, Integer availableSeats, String tiers) {
        return """
                { "eventId": "%s", "name": "%s", "price": %s, "availableSeats": %s, "priceTiers": %s, "sections": [] }"""
                .formatted(eventId, name, price, availableSeats, tiers);
    }

    /** A category JSON object from {@link #category} with an own ZWG price added (TIC-181). */
    private static String withZwgPrice(String category, String zwgPrice) {
        int end = category.lastIndexOf('}');
        return category.substring(0, end) + ", \"zwgPrice\": " + zwgPrice + " }";
    }

    private static void stubByEvents(String eventIds, String... categories) {
        wireMock.stubFor(get(urlPathEqualTo("/seat-categories/by-events"))
                .withQueryParam("eventIds", equalTo(eventIds))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{ \"code\": \"200 OK\", \"message\": \"Categories retrieved successfully\", "
                                + "\"data\": [" + String.join(",", categories) + "] }")));
    }

    private static SeatCategoryGateway cachedGateway() {
        SeatCategoryGateway cached = new SeatCategoryGateway(restTemplate(), passThroughBreakerFactory(),
                "http://localhost:" + wireMock.port(),
                new ReadCacheConfig().readCacheManager(new ReadCacheProperties()));
        cached.setClock(fixedAt("2026-09-08T08:00:00Z"));
        return cached;
    }

    @Test
    @DisplayName("priceFrom: one call for the events not cached, the cheapest ticket now, cached for the next page")
    void priceFrom_oneCallForTheEventsNotCached() {
        UUID cachedEvent = UUID.randomUUID();
        UUID onSale = UUID.randomUUID();
        UUID noCategories = UUID.randomUUID();
        stubVipWithTiers(cachedEvent, "2026-09-08T23:59:59+02:00", 0);
        stubByEvents(onSale + "," + noCategories,
                category(onSale, "VIP", "150.00", 13, """
                        [ { "name": "Early bird", "price": 100.00, "endsAt": "2026-09-08T23:59:59+02:00",
                            "quantity": 100, "sold": 37 } ]"""),
                category(onSale, "Balcony", "120.00", 40, "[]"));
        SeatCategoryGateway gateway = cachedGateway();
        gateway.fetchForEvent(cachedEvent);

        java.util.Map<UUID, com.innbucks.eventservice.dto.EventPriceFromDTO> prices =
                gateway.fetchPriceFrom(List.of(cachedEvent, onSale, noCategories));

        com.innbucks.eventservice.dto.EventPriceFromDTO from = prices.get(onSale);
        assertEquals(new BigDecimal("100.00"), from.getCurrentPrice());
        assertEquals(new BigDecimal("150.00"), from.getFullPrice());
        assertEquals("Early bird", from.getTierName());
        assertEquals("VIP", from.getCategoryName());
        assertTrue(prices.containsKey(cachedEvent));
        assertTrue(!prices.containsKey(noCategories));
        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/seat-categories/by-events")));

        gateway.fetchPriceFrom(List.of(onSale, noCategories));
        gateway.fetchForEvent(onSale);
        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/seat-categories/by-events")));
        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/seat-categories")));
    }

    @Test
    @DisplayName("priceFrom: a sold-out category is skipped; an event wholly sold out is flagged")
    void priceFrom_skipsSoldOutCategories() {
        UUID event = UUID.randomUUID();
        UUID soldOut = UUID.randomUUID();
        stubByEvents(event + "," + soldOut,
                category(event, "GA", "60.00", 0, "[]"),
                category(event, "VIP", "150.00", null, "[]"),
                category(soldOut, "GA", "60.00", 0, "[]"),
                category(soldOut, "VIP", "150.00", 0, "[]"));

        java.util.Map<UUID, com.innbucks.eventservice.dto.EventPriceFromDTO> prices =
                cachedGateway().fetchPriceFrom(List.of(event, soldOut));

        assertEquals("VIP", prices.get(event).getCategoryName());
        assertTrue(!prices.get(event).isSoldOut());
        assertEquals("GA", prices.get(soldOut).getCategoryName());
        assertEquals(new BigDecimal("60.00"), prices.get(soldOut).getCurrentPrice());
        assertTrue(prices.get(soldOut).isSoldOut());
    }

    @Test
    @DisplayName("priceFrom: on the same price now, the lower full price wins")
    void priceFrom_aTieGoesToTheLowerFullPrice() {
        UUID event = UUID.randomUUID();
        stubByEvents(event.toString(),
                category(event, "VIP", "150.00", 5, """
                        [ { "name": "Early bird", "price": 100.00, "quantity": 10, "sold": 0 } ]"""),
                category(event, "Standard", "100.00", 5, "[]"));

        com.innbucks.eventservice.dto.EventPriceFromDTO from = cachedGateway().fetchPriceFrom(List.of(event)).get(event);

        assertEquals("Standard", from.getCategoryName());
        assertEquals(null, from.getTierName());
    }

    @Test
    @DisplayName("priceFrom.zwg (TIC-181): own prices from each type's own ZiG price, types with none skipped")
    void priceFrom_zwgAtOwnPrices() {
        UUID event = UUID.randomUUID();
        UUID usdOnly = UUID.randomUUID();
        stubByEvents(event + "," + usdOnly,
                withZwgPrice(category(event, "VIP", "150.00", 13, """
                        [ { "name": "Early bird", "price": 100.00, "endsAt": "2026-09-08T23:59:59+02:00",
                            "quantity": 100, "sold": 37 } ]"""), "4020.00"),
                category(event, "Balcony", "120.00", 40, "[]"),
                category(usdOnly, "GA", "60.00", 10, "[]"));

        java.util.Map<UUID, com.innbucks.eventservice.dto.EventPriceFromDTO> prices = cachedGateway()
                .fetchPriceFrom(List.of(event, usdOnly),
                        java.util.Map.of(event, com.innbucks.eventservice.zwg.ZwgFromPrice.ownPrices()));

        com.innbucks.eventservice.dto.EventPriceFromDTO.ZwgPriceFrom zwg = prices.get(event).getZwg();
        // Balcony has no ZiG price: VIP is the cheapest in ZiG. 100 x 4020 / 150 = 2680.
        assertEquals("VIP", zwg.getCategoryName());
        assertEquals("2680.00", zwg.getCurrentPrice().toPlainString());
        assertEquals("4020.00", zwg.getFullPrice().toPlainString());
        assertEquals("Early bird", zwg.getTierName());
        assertTrue(!zwg.isSoldOut());
        // An event not named sells in USD only: no ZiG figure at all.
        assertEquals(null, prices.get(usdOnly).getZwg());
    }

    @Test
    @DisplayName("priceFrom.zwg (TIC-181): official rate converts the cheapest USD ticket; one-arg call has none")
    void priceFrom_zwgAtTheOfficialRate() {
        UUID event = UUID.randomUUID();
        stubByEvents(event.toString(),
                category(event, "VIP", "10.00", 5, "[]"),
                category(event, "GA", "4.00", 5, "[]"));
        SeatCategoryGateway gateway = cachedGateway();

        com.innbucks.eventservice.dto.EventPriceFromDTO from = gateway.fetchPriceFrom(List.of(event),
                java.util.Map.of(event, com.innbucks.eventservice.zwg.ZwgFromPrice.officialRate(
                        new BigDecimal("26.83")))).get(event);
        assertEquals("GA", from.getZwg().getCategoryName());
        assertEquals("107.00", from.getZwg().getCurrentPrice().toPlainString());   // 107.32

        assertEquals(null, gateway.fetchPriceFrom(List.of(event)).get(event).getZwg());
    }

    @Test
    @DisplayName("priceFrom: seat-service down gives no price and caches nothing")
    void priceFrom_seatServiceDown_cachesNothing() {
        UUID event = UUID.randomUUID();
        wireMock.stubFor(get(urlPathEqualTo("/seat-categories/by-events"))
                .willReturn(aResponse().withStatus(503)));
        SeatCategoryGateway gateway = cachedGateway();

        assertTrue(gateway.fetchPriceFrom(List.of(event)).isEmpty());

        stubByEvents(event.toString(), category(event, "GA", "60.00", 10, "[]"));
        assertEquals(new BigDecimal("60.00"), gateway.fetchPriceFrom(List.of(event)).get(event).getCurrentPrice());
        wireMock.verify(2, getRequestedFor(urlPathEqualTo("/seat-categories/by-events")));
    }

    // --- a series' date picker (TIC-73): price and a seats-left level ---

    private static String sized(UUID eventId, String name, String price, Integer availableSeats, int allocated) {
        return """
                { "eventId": "%s", "name": "%s", "price": %s, "availableSeats": %s, "priceTiers": [],
                  "sections": [ { "section": "Floor", "seatCount": %d } ] }"""
                .formatted(eventId, name, price, availableSeats, allocated);
    }

    @Test
    @DisplayName("saleSummaries: the seats-left level from every category, and the same from price")
    void saleSummaries_levelsFromTheCategoriesSeatsLeft() {
        UUID plenty = UUID.randomUUID();
        UUID fewByCount = UUID.randomUUID();
        UUID fewByShare = UUID.randomUUID();
        UUID soldOut = UUID.randomUUID();
        UUID unknownCount = UUID.randomUUID();
        UUID noCategories = UUID.randomUUID();
        stubByEvents(String.join(",", plenty.toString(), fewByCount.toString(), fewByShare.toString(),
                        soldOut.toString(), unknownCount.toString(), noCategories.toString()),
                sized(plenty, "GA", "60.00", 50, 100),
                sized(fewByCount, "GA", "60.00", 6, 100),
                sized(fewByCount, "VIP", "150.00", 4, 20),
                sized(fewByShare, "GA", "60.00", 300, 4000),
                sized(soldOut, "GA", "60.00", 0, 100),
                sized(soldOut, "VIP", "150.00", 0, 20),
                sized(unknownCount, "GA", "60.00", 0, 100),
                sized(unknownCount, "VIP", "150.00", null, 20));

        java.util.Map<UUID, SeatCategoryGateway.SaleSummary> summaries = cachedGateway().fetchSaleSummaries(
                List.of(plenty, fewByCount, fewByShare, soldOut, unknownCount, noCategories));

        assertEquals(com.innbucks.eventservice.dto.AvailabilityLevel.AVAILABLE, summaries.get(plenty).availability());
        assertEquals(com.innbucks.eventservice.dto.AvailabilityLevel.FEW_LEFT,
                summaries.get(fewByCount).availability(), "10 left in all is few");
        assertEquals(com.innbucks.eventservice.dto.AvailabilityLevel.FEW_LEFT,
                summaries.get(fewByShare).availability(), "300 of 4000 is under 10%");
        assertEquals(com.innbucks.eventservice.dto.AvailabilityLevel.SOLD_OUT, summaries.get(soldOut).availability());
        assertTrue(summaries.get(soldOut).priceFrom().isSoldOut());
        assertEquals(com.innbucks.eventservice.dto.AvailabilityLevel.AVAILABLE,
                summaries.get(unknownCount).availability(), "an unknown count is never shown sold out");
        assertEquals(new BigDecimal("60.00"), summaries.get(plenty).priceFrom().getCurrentPrice());
        assertTrue(!summaries.containsKey(noCategories), "no categories: the caller shows UNKNOWN");
        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/seat-categories/by-events")));
    }

    @Test
    @DisplayName("saleSummaries: seat-service down gives nothing, so every date shows UNKNOWN")
    void saleSummaries_seatServiceDown_givesNothing() {
        UUID event = UUID.randomUUID();
        wireMock.stubFor(get(urlPathEqualTo("/seat-categories/by-events"))
                .willReturn(aResponse().withStatus(503)));

        assertTrue(cachedGateway().fetchSaleSummaries(List.of(event)).isEmpty());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static CircuitBreakerFactory passThroughBreakerFactory() {
        CircuitBreakerFactory factory = mock(CircuitBreakerFactory.class);
        CircuitBreaker breaker = mock(CircuitBreaker.class);
        when(factory.create(any())).thenReturn(breaker);
        when(breaker.run(any(Supplier.class), any(Function.class))).thenAnswer(inv -> {
            Supplier<?> toRun = inv.getArgument(0);
            Function<Throwable, ?> fallback = inv.getArgument(1);
            try {
                return toRun.get();
            } catch (Throwable t) {
                return fallback.apply(t);
            }
        });
        return factory;
    }
}
