package com.innbucks.bookingservice.zwg;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import com.innbucks.bookingservice.config.PooledHttpClient;
import com.innbucks.bookingservice.config.PooledHttpClientProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contract test for {@link LoyaltyExchangeRateClient} against InnRewards'
 * {@code GET /loyalty/internal/exchange-rates/{currency}} (InnRewards PR #305):
 * the 200 plain object, the 404 NO_FX_RATE, the bodyless 401, a 5xx, a 2xx
 * that is not JSON, and no connection. Only the 200 is a rate and only the
 * 404 NO_FX_RATE is "no rate"; everything else is "could not ask". Built
 * exactly as {@link ZwgConfig} builds it, on the module's pool, without the
 * load balancer (WireMock is a plain address).
 */
class LoyaltyExchangeRateClientContractTest {

    private static final PooledHttpClient POOL = new PooledHttpClient(new PooledHttpClientProperties());
    private static final String PATH = "/loyalty/internal/exchange-rates/ZWG";
    private static final String TOKEN = "test-internal-token";
    private static final UUID RATE_ID = UUID.fromString("5c2d9b7e-1f3a-4c8d-9e0f-1a2b3c4d5e6f");

    private static WireMockServer wireMock;

    @BeforeAll
    static void start() {
        wireMock = new WireMockServer(wireMockConfig().dynamicPort());
        wireMock.start();
    }

    @AfterAll
    static void stop() {
        if (wireMock != null) {
            wireMock.stop();
        }
        POOL.close();
    }

    @AfterEach
    void reset() {
        wireMock.resetAll();
    }

    private static RestClient restClient(String baseUrl) {
        ZwgProperties props = new ZwgProperties();
        props.setRateBaseUrl(baseUrl);
        props.setRateLoadBalanced(false);
        return new ZwgConfig().loyaltyRateRestClient(props, POOL, null);
    }

    private static LoyaltyExchangeRateClient client(Duration ttl, Clock clock) {
        return new LoyaltyExchangeRateClient(restClient("http://localhost:" + wireMock.port()), TOKEN, ttl, clock);
    }

    private static LoyaltyExchangeRateClient client() {
        return client(Duration.ZERO, Clock.systemUTC());
    }

    private static final String RATE_BODY = """
            {"currency":"ZWG","ratePerUsd":26.830000,"rateId":"5c2d9b7e-1f3a-4c8d-9e0f-1a2b3c4d5e6f",
             "effectiveFrom":"2026-12-01T06:00:00Z","source":"ADMIN"}
            """;

    @Test
    @DisplayName("200: the rate, read exactly, with the internal token sent")
    void ok_isTheRate() {
        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(okJson(RATE_BODY)));

        LoyaltyExchangeRateClient.Answer answer = client().rateFor("zwg");

        assertThat(answer).isInstanceOfSatisfying(LoyaltyExchangeRateClient.Rate.class, r -> {
            assertThat(r.currency()).isEqualTo("ZWG");
            assertThat(r.ratePerUsd()).isEqualByComparingTo("26.83");
            assertThat(r.rateId()).isEqualTo(RATE_ID);
            assertThat(r.effectiveFrom()).isEqualTo(Instant.parse("2026-12-01T06:00:00Z"));
            assertThat(r.source()).isEqualTo("ADMIN");
        });
        wireMock.verify(1, getRequestedFor(urlEqualTo(PATH)).withHeader("X-Internal-Token", equalTo(TOKEN)));
    }

    @Test
    @DisplayName("404 NO_FX_RATE: an answer, no rate in force")
    void notFound_isNoRate() {
        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withStatus(404)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"currency\":\"ZWG\",\"error\":\"NO_FX_RATE\"}")));

        assertThat(client().rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.NoRate.class);
    }

    @Test
    @DisplayName("a 404 that is not NO_FX_RATE (a path the service does not know) is NOT 'no rate'")
    void foreignNotFound_isUnavailable() {
        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withStatus(404).withBody("Not Found")));

        assertThat(client().rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);
    }

    @Test
    @DisplayName("401 bodyless (a bad token): could not ask")
    void unauthorized_isUnavailable() {
        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withStatus(401)));

        assertThat(client().rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);
    }

    @Test
    @DisplayName("5xx: could not ask")
    void serverError_isUnavailable() {
        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withStatus(503).withBody("down")));

        assertThat(client().rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);
    }

    @Test
    @DisplayName("a 2xx that is not a JSON object (an edge's HTML page) is never a rate")
    void nonJson2xx_isUnavailable() {
        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "text/html").withBody("<html>Request Rejected</html>")));

        assertThat(client().rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);
    }

    @Test
    @DisplayName("a 2xx whose rate is missing, zero, or for another currency is never a rate")
    void unusableRate_isUnavailable() {
        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(okJson("{\"currency\":\"ZWG\",\"ratePerUsd\":0}")));
        assertThat(client().rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);

        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(okJson("{\"currency\":\"ZAR\",\"ratePerUsd\":18.2}")));
        assertThat(client().rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);
    }

    @Test
    @DisplayName("connection reset, and no server at all: could not ask, never thrown")
    void noConnection_isUnavailable() throws Exception {
        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        assertThat(client().rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        LoyaltyExchangeRateClient refused = new LoyaltyExchangeRateClient(
                restClient("http://localhost:" + closedPort), TOKEN, Duration.ZERO, Clock.systemUTC());
        assertThat(refused.rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);
    }

    @Test
    @DisplayName("guard rails: no token or a malformed currency never reaches the network")
    void guardRails() {
        LoyaltyExchangeRateClient noToken = new LoyaltyExchangeRateClient(
                restClient("http://localhost:" + wireMock.port()), " ", Duration.ZERO, Clock.systemUTC());
        assertThat(noToken.rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);
        assertThat(client().rateFor("ZW G")).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);
        assertThat(client().rateFor(null)).isInstanceOf(LoyaltyExchangeRateClient.Unavailable.class);
        wireMock.verify(0, getRequestedFor(urlEqualTo(PATH)));
    }

    @Test
    @DisplayName("a rate is kept for its TTL; 'no rate' and failures are never kept")
    void onlyAGoodAnswerIsKept() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-16T08:00:00Z"));
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        LoyaltyExchangeRateClient cached = client(Duration.ofSeconds(30), clock);

        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(aResponse().withStatus(503)));
        cached.rateFor("ZWG");
        cached.rateFor("ZWG");
        wireMock.verify(2, getRequestedFor(urlEqualTo(PATH)));

        wireMock.resetRequests();
        wireMock.stubFor(get(urlEqualTo(PATH)).willReturn(okJson(RATE_BODY)));
        assertThat(cached.rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Rate.class);
        now.set(now.get().plusSeconds(29));
        assertThat(cached.rateFor("ZWG")).isInstanceOf(LoyaltyExchangeRateClient.Rate.class);
        wireMock.verify(1, getRequestedFor(urlEqualTo(PATH)));
        now.set(now.get().plusSeconds(2));
        cached.rateFor("ZWG");
        wireMock.verify(2, getRequestedFor(urlEqualTo(PATH)));
    }

    @Test
    @DisplayName("the cache lifetime is capped at 60 seconds")
    void cacheTtlIsCapped() {
        ZwgProperties props = new ZwgProperties();
        props.setRateCacheTtl(Duration.ofMinutes(10));
        assertThat(props.effectiveRateCacheTtl()).isEqualTo(Duration.ofSeconds(60));
        props.setRateCacheTtl(Duration.ofSeconds(-1));
        assertThat(props.effectiveRateCacheTtl()).isEqualTo(Duration.ZERO);
    }
}
