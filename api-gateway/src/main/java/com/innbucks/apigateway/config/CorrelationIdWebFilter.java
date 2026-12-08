package com.innbucks.apigateway.config;

import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Component
public class CorrelationIdWebFilter implements WebFilter, Ordered {

    public static final String HEADER = "X-Correlation-Id";

    /**
     * FC-95: the caller's id is kept only when it is 1 to 64 of letters,
     * digits, '.', '_', ':' or '-'; anything else gets a fresh UUID, so every
     * hop of one request carries the same safe id. Each service checks it
     * again (its own CorrelationIdFilter), because they can be reached without
     * the gateway inside the cell.
     */
    static final java.util.regex.Pattern SHAPE = java.util.regex.Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");

    static String acceptOrMint(String header) {
        return header != null && SHAPE.matcher(header).matches() ? header : UUID.randomUUID().toString();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(HEADER);
        String id = acceptOrMint(incoming);

        ServerHttpRequest mutatedRequest = exchange.getRequest().mutate()
                .header(HEADER, id)
                .build();
        exchange.getResponse().getHeaders().set(HEADER, id);

        return chain.filter(exchange.mutate().request(mutatedRequest).build());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
