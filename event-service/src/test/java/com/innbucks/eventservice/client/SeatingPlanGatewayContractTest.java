package com.innbucks.eventservice.client;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.innbucks.eventservice.config.HttpClientConfig;
import com.innbucks.eventservice.config.PooledHttpClient;
import com.innbucks.eventservice.config.PooledHttpClientProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;

import java.net.ServerSocket;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * booking-service's seating plan calls (TIC-36) on the wire: the token goes
 * out, every answer shape maps, and an outage is never read as "no plan".
 */
class SeatingPlanGatewayContractTest {

    private static final PooledHttpClient POOL = new PooledHttpClient(new PooledHttpClientProperties());
    private static WireMockServer wireMock;
    private static SeatingPlanGateway gateway;

    @BeforeAll
    static void start() {
        wireMock = new WireMockServer(wireMockConfig().dynamicPort());
        wireMock.start();
        gateway = new SeatingPlanGateway(new HttpClientConfig().restTemplate(500, 2000, POOL), passThrough(),
                "http://localhost:" + wireMock.port(), "internal-token");
    }

    @AfterAll
    static void stop() {
        if (wireMock != null) {
            wireMock.stop();
        }
    }

    @AfterEach
    void reset() {
        wireMock.resetAll();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static CircuitBreakerFactory passThrough() {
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

    private static void places(UUID eventId, String data) {
        wireMock.stubFor(get(urlEqualTo("/bookings/internal/seating-plans/" + eventId + "/places"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"code\":\"200 OK\",\"message\":\"Seating plan places\",\"data\":" + data + "}")));
    }

    @Test
    void places_readsThePlan_orNoPlan_withTheToken() {
        UUID withPlan = UUID.randomUUID();
        UUID without = UUID.randomUUID();
        places(withPlan, "{\"eventId\":\"" + withPlan + "\",\"hasPlan\":true,\"places\":315}");
        places(without, "{\"eventId\":\"" + without + "\",\"hasPlan\":false}");

        assertThat(gateway.placesIfKnown(withPlan)).contains(315);
        assertThat(gateway.placesIfKnown(without)).contains(0);
        wireMock.verify(getRequestedFor(urlEqualTo("/bookings/internal/seating-plans/" + withPlan + "/places"))
                .withHeader("X-Internal-Token", equalTo("internal-token")));
    }

    @Test
    void places_anOutageOrAnUnreadableAnswer_isUnknown_neverNoPlan() throws Exception {
        UUID refused = UUID.randomUUID();
        wireMock.stubFor(get(urlEqualTo("/bookings/internal/seating-plans/" + refused + "/places"))
                .willReturn(aResponse().withStatus(401)));
        UUID garbled = UUID.randomUUID();
        places(garbled, "{\"eventId\":\"" + garbled + "\",\"hasPlan\":true}");
        assertThat(gateway.placesIfKnown(refused)).isEqualTo(Optional.empty());
        assertThat(gateway.placesIfKnown(garbled)).isEqualTo(Optional.empty());

        int closed;
        try (ServerSocket socket = new ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        SeatingPlanGateway down = new SeatingPlanGateway(new HttpClientConfig().restTemplate(500, 2000, POOL),
                passThrough(), "http://localhost:" + closed, "internal-token");
        assertThat(down.placesIfKnown(UUID.randomUUID())).isEmpty();
        assertThat(down.copy(UUID.randomUUID(), UUID.randomUUID(), Map.of()))
                .isEqualTo(SeatingPlanGateway.Copy.UNAVAILABLE);
    }

    // ---- TIC-45: published maps ---------------------------------------

    private static final String PUBLISHED = "/bookings/internal/seating-plans/published";

    private static void published(String data) {
        wireMock.stubFor(get(urlPathEqualTo(PUBLISHED))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"code\":\"200 OK\",\"message\":\"Published seating plans\",\"data\":"
                                + data + "}")));
    }

    @Test
    void publishedMaps_namesEachEventsMap_andLeavesTheOthersOut() {
        UUID seated = UUID.randomUUID();
        UUID plain = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        published("[{\"eventId\":\"" + seated + "\",\"layoutVersionId\":\"" + version + "\"},"
                + "{\"eventId\":\"not-a-uuid\",\"layoutVersionId\":\"" + version + "\"}]");

        assertThat(gateway.publishedMaps(java.util.List.of(seated, plain))).containsExactly(Map.entry(seated, version));
        wireMock.verify(getRequestedFor(urlPathEqualTo(PUBLISHED))
                .withHeader("X-Internal-Token", equalTo("internal-token"))
                .withQueryParam("eventIds", equalTo(seated.toString()))
                .withQueryParam("eventIds", equalTo(plain.toString())));
    }

    @Test
    void publishedMaps_anOutageOrAnUnreadableAnswer_isNoMap_andAsksNothingForNoEvents() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo(PUBLISHED)).willReturn(aResponse().withStatus(500)));
        assertThat(gateway.publishedMaps(java.util.List.of(UUID.randomUUID()))).isEmpty();
        published("{\"not\":\"a list\"}");
        assertThat(gateway.publishedMaps(java.util.List.of(UUID.randomUUID()))).isEmpty();

        wireMock.resetAll();
        assertThat(gateway.publishedMaps(java.util.List.of())).isEmpty();
        wireMock.verify(0, getRequestedFor(urlPathEqualTo(PUBLISHED)));
    }

    @Test
    void publishedMaps_cachesEveryAnswer_includingNoPlan_butNeverAFailure() {
        org.springframework.cache.concurrent.ConcurrentMapCacheManager caches =
                new org.springframework.cache.concurrent.ConcurrentMapCacheManager(
                        com.innbucks.eventservice.cache.ReadCacheConfig.SEATING_MAPS);
        SeatingPlanGateway cached = new SeatingPlanGateway(new HttpClientConfig().restTemplate(500, 2000, POOL),
                passThrough(), "http://localhost:" + wireMock.port(), "internal-token", caches);
        UUID seated = UUID.randomUUID();
        UUID plain = UUID.randomUUID();
        UUID version = UUID.randomUUID();

        wireMock.stubFor(get(urlPathEqualTo(PUBLISHED)).willReturn(aResponse().withStatus(503)));
        assertThat(cached.publishedMaps(java.util.List.of(seated))).isEmpty();

        published("[{\"eventId\":\"" + seated + "\",\"layoutVersionId\":\"" + version + "\"}]");
        assertThat(cached.publishedMaps(java.util.List.of(seated, plain))).containsExactly(Map.entry(seated, version));
        assertThat(cached.publishedMaps(java.util.List.of(seated, plain))).containsExactly(Map.entry(seated, version));
        // The failure was not cached (asked again), and the answer, "no plan" included, was (asked once more only).
        wireMock.verify(2, getRequestedFor(urlPathEqualTo(PUBLISHED)));
    }

    @Test
    void copy_sendsTheMapping_andMapsEveryOutcome() {
        UUID template = UUID.randomUUID();
        UUID date = UUID.randomUUID();
        UUID templateType = UUID.randomUUID();
        UUID dateType = UUID.randomUUID();
        for (String outcome : new String[] {"COPIED", "ALREADY_HAS_PLAN", "NO_TEMPLATE_PLAN"}) {
            wireMock.stubFor(post(urlEqualTo("/bookings/internal/seating-plans/copy"))
                    .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                            .withBody("{\"code\":\"200 OK\",\"data\":{\"outcome\":\"" + outcome + "\"}}")));
            assertThat(gateway.copy(template, date, Map.of(templateType, dateType)))
                    .as(outcome).isEqualTo(SeatingPlanGateway.Copy.DONE);
        }
        wireMock.verify(postRequestedFor(urlEqualTo("/bookings/internal/seating-plans/copy"))
                .withHeader("X-Internal-Token", equalTo("internal-token"))
                .withRequestBody(matchingJsonPath("$.templateEventId", equalTo(template.toString())))
                .withRequestBody(matchingJsonPath("$.dateEventId", equalTo(date.toString())))
                .withRequestBody(matchingJsonPath("$.categoryIds['" + templateType + "']",
                        equalTo(dateType.toString()))));

        wireMock.stubFor(post(urlEqualTo("/bookings/internal/seating-plans/copy"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"code\":\"200 OK\",\"data\":{\"outcome\":\"TICKET_TYPES_DIFFER\"}}")));
        assertThat(gateway.copy(template, date, Map.of())).isEqualTo(SeatingPlanGateway.Copy.REFUSED);

        wireMock.stubFor(post(urlEqualTo("/bookings/internal/seating-plans/copy"))
                .willReturn(aResponse().withStatus(400)));
        assertThat(gateway.copy(template, date, Map.of())).isEqualTo(SeatingPlanGateway.Copy.REFUSED);

        wireMock.stubFor(post(urlEqualTo("/bookings/internal/seating-plans/copy"))
                .willReturn(aResponse().withStatus(503)));
        assertThat(gateway.copy(template, date, Map.of())).isEqualTo(SeatingPlanGateway.Copy.UNAVAILABLE);
    }
}
