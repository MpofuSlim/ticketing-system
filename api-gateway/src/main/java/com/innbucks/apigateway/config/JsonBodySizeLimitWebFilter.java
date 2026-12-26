package com.innbucks.apigateway.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A request-body ceiling for the bodies the services PARSE whole in memory:
 * JSON ({@code application/json}, {@code application/*+json}) and URL-encoded
 * forms (FC-86). Before it, nothing between nginx ({@code client_max_body_size}
 * 50 MB) and the services' JSON parsers bounded a body, so any caller could make
 * a service hold tens of megabytes per request, on every public route.
 *
 * <p><b>Limits.</b> {@code gateway.request-size.json-max} (2 MiB): booking's
 * largest legitimate body (20 tickets, each with up to 20 answers of 2000
 * characters) and every other JSON body fit with room to spare. Seating layout
 * writes ({@code /seating-layouts/**}, event-service caps them at 5 MB itself,
 * {@code LayoutBodySizeFilter}) and seating plans ({@code /seating-plans/**},
 * a stadium's seat lists) get {@code gateway.request-size.seating-max} (6 MiB),
 * so event-service's own 413 still answers a layout between 5 and 6 MB.
 *
 * <p><b>Not limited here, deliberately:</b> every upload. They are
 * {@code multipart/form-data} (event and series banners, layout images and
 * section photos, the shop-staff and loyalty CSV imports, voucher lists,
 * marketplace listing images) and each service bounds its own
 * ({@code spring.servlet.multipart.*}); the KYC-style raw {@code image/jpeg}
 * bodies are not routed through this gateway. Only the content types above are
 * checked, so an upload can never meet this limit.
 *
 * <p><b>The two payment webhooks</b> ({@link #WEBHOOK_PATHS}) are the exception:
 * {@link #WEBHOOK_MAX} whatever the content type, none included. Partners post to
 * them with no sign-in, payment-service reads the body whole as text, and a real
 * update is under 2 KB. payment-service holds the same limit itself
 * ({@code RequestBodyLimitFilter}).
 *
 * <p><b>How.</b> A declared {@code Content-Length} over the limit is answered
 * {@code 413} in the standard envelope before anything is read or routed. A body
 * with no length (chunked) is counted as it streams and fails once it passes the
 * limit; behind nginx, which buffers request bodies, every body arrives with a
 * length. Counted on {@code gateway.request_too_large{kind}}.
 *
 * <p>A {@code Content-Type} that can't be read is {@code 415}: it was an
 * unhandled exception, so a 500 with a stack trace, on any path.
 */
@Component
public class JsonBodySizeLimitWebFilter implements WebFilter, Ordered {

    static final String METRIC = "gateway.request_too_large";
    /** 413, spelt as the fleet's envelopes spell it ({@code "413 PAYLOAD_TOO_LARGE"}). */
    static final HttpStatusCode TOO_LARGE = HttpStatusCode.valueOf(413);
    static final List<String> SEATING_PREFIXES = List.of("/seating-layouts/", "/seating-plans/");
    static final List<String> WEBHOOK_PATHS = List.of("/payments/ecocash/notify", "/payments/paynow/result");
    static final long WEBHOOK_MAX = DataSize.ofKilobytes(64).toBytes();

    /** Matched decoded, as the routes match them, so no other spelling of the path escapes the limit. */
    private static final List<PathPattern> WEBHOOKS = WEBHOOK_PATHS.stream()
            .map(PathPatternParser.defaultInstance::parse).toList();

    private final long jsonMax;
    private final long seatingMax;
    private final Counter declared;
    private final Counter streamed;

    public JsonBodySizeLimitWebFilter(
            @Value("${gateway.request-size.json-max:2MB}") DataSize jsonMax,
            @Value("${gateway.request-size.seating-max:6MB}") DataSize seatingMax,
            ObjectProvider<MeterRegistry> registry) {
        this.jsonMax = jsonMax.toBytes();
        this.seatingMax = seatingMax.toBytes();
        MeterRegistry meters = registry.getIfAvailable();
        this.declared = meters == null ? null : Counter.builder(METRIC)
                .description("Request bodies refused 413 for being over the JSON/form size limit")
                .tag("kind", "declared").register(meters);
        this.streamed = meters == null ? null : Counter.builder(METRIC)
                .description("Request bodies refused 413 for being over the JSON/form size limit")
                .tag("kind", "streamed").register(meters);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        PathContainer path = request.getPath().pathWithinApplication();
        boolean webhook = isWebhook(path);
        if (!webhook) {
            MediaType type;
            try {
                type = request.getHeaders().getContentType();
            } catch (InvalidMediaTypeException e) {
                return refuse(exchange.getResponse(), HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                        "{\"code\":\"415 UNSUPPORTED_MEDIA_TYPE\",\"message\":\"The Content-Type header can't be read.\","
                                + "\"data\":{\"errorCode\":\"content_type_invalid\"}}");
            }
            if (!isParsedWhole(type)) {
                return chain.filter(exchange);
            }
        }
        long limit = webhook ? WEBHOOK_MAX : limitFor(path.value());
        long length = request.getHeaders().getContentLength();
        if (length > limit) {
            increment(declared);
            return tooLarge(exchange.getResponse(), limit);
        }
        if (length >= 0) {
            return chain.filter(exchange);
        }
        AtomicLong seen = new AtomicLong();
        ServerHttpRequest bounded = new ServerHttpRequestDecorator(request) {
            @Override
            public Flux<DataBuffer> getBody() {
                return super.getBody().map(buffer -> {
                    if (seen.addAndGet(buffer.readableByteCount()) > limit) {
                        DataBufferUtils.release(buffer);
                        increment(streamed);
                        throw new ResponseStatusException(TOO_LARGE,
                                "The request body is too large.");
                    }
                    return buffer;
                });
            }
        };
        return chain.filter(exchange.mutate().request(bounded).build());
    }

    long limitFor(String path) {
        for (String prefix : SEATING_PREFIXES) {
            if (path.startsWith(prefix) || path.equals(prefix.substring(0, prefix.length() - 1))) {
                return seatingMax;
            }
        }
        return jsonMax;
    }

    static boolean isWebhook(PathContainer path) {
        return WEBHOOKS.stream().anyMatch(webhook -> webhook.matches(path));
    }

    static boolean isParsedWhole(MediaType type) {
        if (type == null) {
            return false;
        }
        if (MediaType.APPLICATION_FORM_URLENCODED.isCompatibleWith(type)) {
            return true;
        }
        if (!"application".equalsIgnoreCase(type.getType())) {
            return false;
        }
        String subtype = type.getSubtype().toLowerCase(java.util.Locale.ROOT);
        return subtype.equals("json") || subtype.endsWith("+json");
    }

    private static Mono<Void> tooLarge(ServerHttpResponse response, long limit) {
        return refuse(response, TOO_LARGE,
                "{\"code\":\"413 PAYLOAD_TOO_LARGE\",\"message\":\"The request body is too large.\","
                        + "\"data\":{\"errorCode\":\"request_too_large\",\"maxBytes\":" + limit + "}}");
    }

    /** Answered before the body is read, so the connection is closed rather than reused. */
    private static Mono<Void> refuse(ServerHttpResponse response, HttpStatusCode status, String body) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().set("Connection", "close");
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    private static void increment(Counter counter) {
        if (counter != null) {
            counter.increment();
        }
    }

    @Override
    public int getOrder() {
        // Right after the correlation id, before Spring Security and routing.
        return Ordered.HIGHEST_PRECEDENCE + 5;
    }
}
