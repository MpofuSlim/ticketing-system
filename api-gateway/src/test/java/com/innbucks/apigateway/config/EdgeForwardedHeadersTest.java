package com.innbucks.apigateway.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.server.adapter.ForwardedHeaderTransformer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-86: a caller's forwarded headers can no longer move the request past the
 * Swagger Basic gate. Before {@link EdgeForwardedHeadersConfig},
 * {@code GET /api-docs} with {@code X-Forwarded-Prefix: /user-service/v3} was
 * matched by Spring Security as {@code /api-docs} (permitAll) and by the route
 * table as {@code /user-service/v3/api-docs}, so it was proxied to
 * user-service's OpenAPI document with no login (a 503 here, where no backend
 * runs; the spec in a cell).
 */
@SpringBootTest(properties = {
        "swagger.auth.username=swaggeruser",
        "swagger.auth.password=s3cret-pw"
})
@ActiveProfiles("test")
class EdgeForwardedHeadersTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ForwardedHeaderTransformer transformer;

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToApplicationContext(context).configureClient().build();
    }

    @Test
    @DisplayName("a forged X-Forwarded-Prefix no longer routes a request to a service's OpenAPI document")
    void forgedPrefix_isNotRoutedPastTheGate() {
        for (String service : new String[] {"user-service", "payment-service", "loans-service"}) {
            client.get().uri("/api-docs")
                    .header("X-Forwarded-Prefix", "/" + service + "/v3")
                    .exchange()
                    .expectStatus().isNotFound();
            client.get().uri("/v3/api-docs")
                    .header("X-Forwarded-Prefix", "/" + service)
                    .exchange()
                    .expectStatus().isUnauthorized();
            client.get().uri("/api-docs")
                    .header("x-forwarded-prefix", "/" + service + "/v3")
                    .exchange()
                    .expectStatus().isNotFound();
        }
    }

    @Test
    @DisplayName("the real path is still gated whatever forwarded headers come with it")
    void realPath_staysGated() {
        client.get().uri("/user-service/v3/api-docs")
                .header("X-Forwarded-Prefix", "/x")
                .header("Forwarded", "for=1.2.3.4;host=evil.example;proto=https")
                .header("X-Forwarded-Host", "evil.example")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    @DisplayName("the transformer drops Forwarded, X-Forwarded-Prefix/Host/Port/Ssl and keeps nginx's Proto")
    void transformer_dropsWhatTheEdgeNeverSets() {
        ServerHttpRequest in = MockServerHttpRequest.get("http://gateway:8080/events")
                .header("Host", "dtx.innbucks.co.zw")
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Prefix", "/user-service/v3")
                .header("Forwarded", "host=evil.example;proto=http")
                .header("X-Forwarded-Host", "evil.example")
                .header("X-Forwarded-Port", "8443")
                .header("X-Forwarded-Ssl", "off")
                .build();

        ServerHttpRequest out = transformer.apply(in);

        assertThat(out.getPath().value()).isEqualTo("/events");
        assertThat(out.getPath().contextPath().value()).isEmpty();
        assertThat(out.getURI().getScheme()).isEqualTo("https");
        assertThat(out.getURI().getHost()).isNotEqualTo("evil.example");
        assertThat(out.getURI().getPort()).isNotEqualTo(8443);
        for (String name : EdgeForwardedHeadersConfig.UNTRUSTED) {
            assertThat(out.getHeaders().getFirst(name)).as(name).isNull();
        }
    }
}
