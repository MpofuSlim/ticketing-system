package com.innbucks.apigateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.adapter.ForwardedHeaderTransformer;

import java.util.List;

/**
 * The gateway's {@code server.forward-headers-strategy: framework} transformer,
 * with the forwarded headers nginx does NOT set dropped first (FC-86).
 *
 * <p><b>Why.</b> Spring's {@link ForwardedHeaderTransformer} runs before every
 * filter, Spring Security and the route predicates included. It applied a
 * caller's {@code X-Forwarded-Prefix} to the request: the prefix became the
 * context path and the full path became prefix + path. Security matches the
 * path WITHIN the application, the route predicates match the full path, so
 * {@code GET /api-docs} with {@code X-Forwarded-Prefix: /user-service/v3}
 * passed the Swagger Basic gate (and its production 404) as a path it does not
 * cover, then matched {@code /user-service/v3/api-docs} and was proxied to the
 * backend's OpenAPI document with no login. A caller's {@code Forwarded} and
 * {@code X-Forwarded-Host} / {@code -Port} / {@code -Ssl} likewise chose the
 * scheme and host of every URL the gateway builds (redirect {@code Location}s,
 * Swagger links).
 *
 * <p><b>What stays.</b> Host nginx sets {@code Host}, {@code X-Forwarded-Proto},
 * {@code X-Real-IP} and {@code X-Forwarded-For} on every request and overwrites
 * whatever the caller sent under those names ({@code deploy/k8s/README.md}
 * §3.1), so those are kept. Nothing legitimate sends the dropped ones: the edge
 * never sends {@code X-Forwarded-Prefix} (the public prefix is
 * {@code PUBLIC_API_PREFIX}, plain config), and nginx sends no {@code Forwarded}
 * or other {@code X-Forwarded-*}. Header names are case-insensitive.
 *
 * <p>Boot's own transformer bean is {@code @ConditionalOnMissingBean}, so this
 * one replaces it; the bean name is the one {@code WebHttpHandlerBuilder} looks
 * up. Pinned by {@code EdgeForwardedHeadersTest}.
 */
@Configuration
public class EdgeForwardedHeadersConfig {

    /** Forwarded headers the edge never sets, so any value is the caller's. */
    static final List<String> UNTRUSTED = List.of(
            "Forwarded",
            "X-Forwarded-Prefix",
            "X-Forwarded-Host",
            "X-Forwarded-Port",
            "X-Forwarded-Ssl");

    @Bean
    public ForwardedHeaderTransformer forwardedHeaderTransformer() {
        return new EdgeForwardedHeaderTransformer();
    }

    static final class EdgeForwardedHeaderTransformer extends ForwardedHeaderTransformer {
        @Override
        public ServerHttpRequest apply(ServerHttpRequest request) {
            return super.apply(withoutUntrusted(request));
        }
    }

    static ServerHttpRequest withoutUntrusted(ServerHttpRequest request) {
        boolean any = false;
        for (String name : UNTRUSTED) {
            if (request.getHeaders().getFirst(name) != null) {
                any = true;
                break;
            }
        }
        if (!any) {
            return request;
        }
        return request.mutate().headers(h -> UNTRUSTED.forEach(h::remove)).build();
    }
}
