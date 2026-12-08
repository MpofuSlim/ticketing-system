package com.innbucks.bookingservice.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@Configuration
public class CorrelationIdFilter {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    /**
     * FC-95: the caller's id is kept only when it is 1 to 64 of letters,
     * digits, '.', '_', ':' or '-' (a UUID or a W3C trace id fits). Anything
     * else gets a fresh UUID. The id is written to the audit chain's
     * {@code correlation_id} (64 characters), echoed in the response header
     * and printed in every log line of the request: a longer one made the
     * audit insert fail, so the request left no audit row.
     */
    static final java.util.regex.Pattern SHAPE = java.util.regex.Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");

    static String acceptOrMint(String header) {
        return header != null && SHAPE.matcher(header).matches() ? header : UUID.randomUUID().toString();
    }

    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> correlationIdFilterRegistration() {
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>();
        reg.setFilter(new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                String id = acceptOrMint(request.getHeader(HEADER));
                MDC.put(MDC_KEY, id);
                response.setHeader(HEADER, id);
                try {
                    chain.doFilter(request, response);
                } finally {
                    MDC.remove(MDC_KEY);
                }
            }
        });
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE);
        reg.addUrlPatterns("/*");
        return reg;
    }
}
