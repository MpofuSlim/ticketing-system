package com.innbucks.seatservice.config;

import com.innbucks.seatservice.security.JwtFilter;
import com.innbucks.seatservice.security.MetricsScrapeAuthFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtFilter jwtFilter;
    private final MetricsScrapeAuthFilter metricsScrapeAuthFilter;

    // CORS lives exclusively on the api-gateway (globalcors + RemoveResponseHeader
    // filters per PR #182). Browsers only ever talk to the gateway, so a per-service
    // CorsConfigurationSource here would just emit a second set of headers that
    // collide with the gateway's and trip its DefaultCorsProcessor with "Invalid
    // CORS request". Don't re-introduce a service-level CORS config without also
    // un-doing the gateway-side strip.

    @Bean
    public SecurityFilterChain apiChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                // Every request carries its own token, so nothing here keeps a server session.
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/swagger-ui/**").permitAll()
                        .requestMatchers("/swagger-ui.html").permitAll()
                        .requestMatchers("/v3/api-docs/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        // Public — anyone can view seats and categories
                        .requestMatchers(HttpMethod.GET, "/seats/**").permitAll()
                        // Covers GET /seat-categories/internal/** too (booking-service's
                        // tier-ending reminders): the controller checks X-Internal-Token
                        // and the gateway's seat-internal-deny keeps it off the internet.
                        .requestMatchers(HttpMethod.GET, "/seat-categories/**").permitAll()
                        // event-service's series generator copying a template's layout
                        // onto a new date. Same trio: the controller checks
                        // X-Internal-Token, the gateway's seat-internal-deny keeps
                        // /seat-categories/internal/** off the internet. POST, so the
                        // GET permit above never covered it.
                        .requestMatchers(HttpMethod.POST, "/seat-categories/internal/copy").permitAll()
                        // event-service setting one price on every future date of a
                        // series (TIC-71). The same trio as the copy above.
                        .requestMatchers(HttpMethod.POST, "/seat-categories/internal/price-by-name").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        // Everything else requires authentication
                        .anyRequest().authenticated()
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) -> {
                            res.setContentType("application/json");
                            res.setStatus(401);
                            res.getWriter().write(
                                    "{\"code\":\"401 UNAUTHORIZED\",\"message\":\"Invalid token\",\"data\":null}");
                        })
                        .accessDeniedHandler((req, res, e) -> {
                            res.setContentType("application/json");
                            res.setStatus(403);
                            res.getWriter().write(
                                    "{\"code\":\"403 FORBIDDEN\",\"message\":\"Forbidden - insufficient role\",\"data\":null}");
                        })
                )
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                // Static-token auth for the Prometheus scraper on /actuator/prometheus
                // (see MetricsScrapeAuthFilter). No-ops for every other request.
                .addFilterBefore(metricsScrapeAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
