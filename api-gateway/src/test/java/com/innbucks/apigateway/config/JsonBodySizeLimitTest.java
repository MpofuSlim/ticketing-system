package com.innbucks.apigateway.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FC-86: JSON and URL-encoded bodies over the gateway's limit are refused 413 in
 * the standard envelope before anything is routed; uploads (multipart, images,
 * CSV) are never checked here, and seating layouts and plans get the larger
 * limit. Before, nothing between nginx (50 MB) and the services' parsers bounded
 * a JSON body.
 */
@SpringBootTest
@ActiveProfiles("test")
class JsonBodySizeLimitTest {

    private static final int MB = 1024 * 1024;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private JsonBodySizeLimitWebFilter filter;

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToApplicationContext(context).configureClient().build();
    }

    private static byte[] json(int size) {
        byte[] body = new byte[size];
        Arrays.fill(body, (byte) ' ');
        body[0] = '{';
        body[size - 1] = '}';
        return body;
    }

    @Test
    @DisplayName("a JSON body over 2 MiB is 413 in the envelope, before routing")
    void bigJson_is413() {
        client.post().uri("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(json(2 * MB + 1))
                .exchange()
                .expectStatus().isEqualTo(413)
                .expectBody()
                .jsonPath("$.code").isEqualTo("413 PAYLOAD_TOO_LARGE")
                .jsonPath("$.message").isEqualTo("The request body is too large.")
                .jsonPath("$.data.errorCode").isEqualTo("request_too_large")
                .jsonPath("$.data.maxBytes").isEqualTo(2 * MB);
    }

    @Test
    @DisplayName("+json and URL-encoded forms are limited too")
    void otherParsedTypes_areLimited() {
        client.post().uri("/bookings")
                .contentType(MediaType.parseMediaType("application/merge-patch+json"))
                .bodyValue(json(2 * MB + 1))
                .exchange()
                .expectStatus().isEqualTo(413);
        client.post().uri("/payments/paynow/result")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .bodyValue(json(2 * MB + 1))
                .exchange()
                .expectStatus().isEqualTo(413);
    }

    @Test
    @DisplayName("a JSON body under the limit is routed as before")
    void smallJson_passes() {
        client.post().uri("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(json(2 * MB))
                .exchange()
                .expectStatus().value(status -> assertThat(status).isNotEqualTo(413));
    }

    @Test
    @DisplayName("a 5.5 MB seating layout or plan is passed on (event-service caps a layout at 5 MB itself)")
    void seating_getsTheLargerLimit() {
        for (String path : new String[] {"/seating-layouts/7/versions/1", "/seating-plans/events/9"}) {
            client.put().uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(json(5 * MB + MB / 2))
                    .exchange()
                    .expectStatus().value(status -> assertThat(status).as(path).isNotEqualTo(413));
            client.put().uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(json(6 * MB + 1))
                    .exchange()
                    .expectStatus().isEqualTo(413);
        }
    }

    @Test
    @DisplayName("uploads are never checked here: multipart, images, CSV")
    void uploads_areNotLimitedHere() {
        String[][] uploads = {
                {"/events/5/banner", "multipart/form-data; boundary=x"},
                {"/seating-layouts/7/versions/1/image", "multipart/form-data; boundary=x"},
                {"/admin/shop-staff/users/bulk", "multipart/form-data; boundary=x"},
                {"/marketplace/listings", "multipart/form-data; boundary=x"},
                {"/loyalty/shops/bulk-upload", "multipart/form-data; boundary=x"},
                {"/events/5/banner", "image/jpeg"},
                {"/admin/shop-staff/users/bulk", "text/csv"},
        };
        for (String[] upload : uploads) {
            client.post().uri(upload[0])
                    .contentType(MediaType.parseMediaType(upload[1]))
                    .bodyValue(json(8 * MB))
                    .exchange()
                    .expectStatus().value(status -> assertThat(status).as(upload[0] + " " + upload[1])
                            .isNotEqualTo(413));
        }
    }

    @Test
    @DisplayName("a chunked JSON body (no Content-Length) fails once it passes the limit")
    void chunkedJson_isCountedAsItStreams() {
        DefaultDataBufferFactory buffers = new DefaultDataBufferFactory();
        Flux<DataBuffer> body = Flux.range(0, 5).map(i -> buffers.wrap(new byte[MB]));
        MockServerHttpRequest request = MockServerHttpRequest.post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        Mono<Void> result = filter.filter(exchange, ex -> DataBufferUtils.join(ex.getRequest().getBody())
                .doOnNext(DataBufferUtils::release).then());

        assertThatThrownBy(result::block)
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(413));
    }

    @Test
    @DisplayName("a payment webhook over 64 KB is 413 whatever its content type")
    void webhooks_areHeldTo64Kb_whateverTheContentType() {
        int limit = 64 * 1024;
        for (String path : JsonBodySizeLimitWebFilter.WEBHOOK_PATHS) {
            for (String type : new String[] {"application/json", "application/x-www-form-urlencoded",
                    "text/plain", "application/octet-stream", "multipart/form-data; boundary=x"}) {
                client.post().uri(path)
                        .contentType(MediaType.parseMediaType(type))
                        .bodyValue(json(limit + 1))
                        .exchange()
                        .expectStatus().isEqualTo(413)
                        .expectBody()
                        .jsonPath("$.data.errorCode").isEqualTo("request_too_large")
                        .jsonPath("$.data.maxBytes").isEqualTo(limit);
            }
            client.post().uri(path)
                    .contentType(MediaType.TEXT_PLAIN)
                    .bodyValue(json(limit))
                    .exchange()
                    .expectStatus().value(status -> assertThat(status).as(path).isNotEqualTo(413));
        }
    }

    @Test
    @DisplayName("a webhook with no content type and no length fails once it passes 64 KB")
    void anUndeclaredWebhookBody_isCountedAsItStreams() {
        DefaultDataBufferFactory buffers = new DefaultDataBufferFactory();
        for (String path : JsonBodySizeLimitWebFilter.WEBHOOK_PATHS) {
            Flux<DataBuffer> body = Flux.range(0, 5).map(i -> buffers.wrap(new byte[16 * 1024]));
            MockServerWebExchange exchange =
                    MockServerWebExchange.from(MockServerHttpRequest.post(path).body(body));

            Mono<Void> result = filter.filter(exchange, ex -> DataBufferUtils.join(ex.getRequest().getBody())
                    .doOnNext(DataBufferUtils::release).then());

            assertThatThrownBy(result::block)
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(413));
        }
    }

    @Test
    void aWebhookSpeltAnotherWay_isStillAWebhook() {
        assertThat(isWebhook("/payments/ecocash/notify")).isTrue();
        assertThat(isWebhook("/payments/ecocash/%6Eotify")).isTrue();
        assertThat(isWebhook("/payments/paynow/result;v=1")).isTrue();
        assertThat(isWebhook("/payments/paynow/results")).isFalse();
        assertThat(isWebhook("/payments")).isFalse();
    }

    private static boolean isWebhook(String path) {
        return JsonBodySizeLimitWebFilter.isWebhook(PathContainer.parsePath(path));
    }

    @Test
    @DisplayName("a Content-Type that can't be read is 415 in the envelope, not a 500")
    void anUnreadableContentType_is415() {
        for (String type : new String[] {"x", "application/", "application/json;charset=no such"}) {
            client.get().uri("/events").header("Content-Type", type)
                    .exchange()
                    .expectStatus().isEqualTo(415)
                    .expectBody()
                    .jsonPath("$.code").isEqualTo("415 UNSUPPORTED_MEDIA_TYPE")
                    .jsonPath("$.message").isEqualTo("The Content-Type header can't be read.")
                    .jsonPath("$.data.errorCode").isEqualTo("content_type_invalid");
        }
    }

    @Test
    void limitFor_pathPrefixes() {
        assertThat(filter.limitFor("/seating-layouts/validate")).isEqualTo(6L * MB);
        assertThat(filter.limitFor("/seating-layouts")).isEqualTo(6L * MB);
        assertThat(filter.limitFor("/seating-plans/events/1")).isEqualTo(6L * MB);
        assertThat(filter.limitFor("/seating-layouts-x/1")).isEqualTo(2L * MB);
        assertThat(filter.limitFor("/bookings")).isEqualTo(2L * MB);
    }
}
