package com.innbucks.eventservice.security;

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
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/swagger-ui/**").permitAll()
                        .requestMatchers("/swagger-ui.html").permitAll()
                        .requestMatchers("/v3/api-docs/**").permitAll()
                        // Inactive = drafts + admin-rejected events: authenticated only
                        // (URL-level backstop for the @PreAuthorize on GET /events/inactive,
                        // so a dropped annotation can't silently expose it). MUST precede
                        // the broad /events/** permitAll below — first match wins.
                        .requestMatchers(HttpMethod.GET, "/events/inactive").authenticated()
                        // The staff review queue (V17): unpublished events awaiting a
                        // decision. Same reason, same place: before the permitAll.
                        .requestMatchers(HttpMethod.GET, "/events/review-queue").authenticated()
                        // The super-app scanner's own events and invites: read from
                        // the caller's session, so it is meaningless and must not be
                        // reachable anonymously. Same reason as the line above for
                        // sitting before the GET /events/** permitAll.
                        .requestMatchers(HttpMethod.GET, "/events/gate").authenticated()
                        // The sales agent's own selling events (V21): read from the
                        // caller's session, same reason, same place.
                        .requestMatchers(HttpMethod.GET, "/events/sales").authenticated()
                        // Who moved an event's sales window (V22): the organizer's
                        // and staff's record, never public. Same reason, same place.
                        .requestMatchers(HttpMethod.GET, "/events/*/sales-window/history").authenticated()
                        // Recurring series (V24): an organizer's and staff's set-up, never
                        // public. Same reason, same place: before the GET permitAll below,
                        // which would otherwise answer GET /events/series anonymously.
                        // TIC-73: one month of a series' public dates, for a buyer's date picker.
                        .requestMatchers(HttpMethod.GET, "/events/series/*/dates").permitAll()
                        .requestMatchers(HttpMethod.GET, "/events/series", "/events/series/**").authenticated()
                        .requestMatchers(HttpMethod.GET, "/events").permitAll()
                        // Internal: full event lookup (tenantUserUuid intact) for sibling
                        // services — booking-service's ownership checks + tenant capture.
                        // Controller enforces X-Internal-Token; gateway's
                        // event-internal-deny blocks the path at the edge. Technically
                        // shadowed by the broad GET /events/** permitAll below, but kept
                        // explicit so tightening that rule can't silently 401 S2S calls.
                        .requestMatchers(HttpMethod.GET, "/events/internal/*").permitAll()
                        // user-service's "is this number on a gate team" question
                        // (gate phone sign-in). POST, so the GET permits above and
                        // below never covered it; the controller checks the token.
                        .requestMatchers(HttpMethod.POST, "/events/internal/team-phone").permitAll()
                        // Banner WRITE (replace / clear) is organizer-only. The
                        // permitAll below is GET-scoped so POST/PUT/DELETE already
                        // fall through to anyRequest().authenticated(); stated
                        // explicitly as a URL-level backstop for the @PreAuthorize,
                        // and so that anyone widening the rule below to all methods
                        // can see this TRIO must stay authenticated. GET
                        // /events/{id}/banner remains public — it serves the poster
                        // on the listing page.
                        //
                        // POST is listed because it is now a banner-write verb too:
                        // #606 made it an alias for PUT (Cloudflare's WAF blocks
                        // PUT+multipart before it reaches origin, so POST is the only
                        // verb a browser can upload with). Without this line the
                        // backstop would name two of the three write verbs, and
                        // widening the GET rule below to all methods would silently
                        // make the ACTUAL upload path public while the two protected
                        // ones stayed visibly listed.
                        .requestMatchers(HttpMethod.POST, "/events/*/banner").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/events/*/banner").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/events/*/banner").authenticated()
                        .requestMatchers(HttpMethod.GET, "/events/**").permitAll()
                        // An APPROVED seating layout version (TIC-35), for anyone: it never
                        // changes and carries no owner. Exactly this path; every other
                        // /venues and /seating-layouts call needs a session.
                        .requestMatchers(HttpMethod.GET, "/seating-layouts/approved/*").permitAll()
                        // A layout image file (TIC-2): its address is the hash of
                        // the upload, never guessable, and it never changes.
                        .requestMatchers(HttpMethod.GET, "/seating-layouts/images/*/*").permitAll()
                        // Internal: booking-service decrements availability on confirm.
                        .requestMatchers(HttpMethod.PATCH, "/events/*/availability/consume").permitAll()
                        // Internal: booking-service restores availability on reverse of a
                        // confirmed booking (admin refund, future veengu real-payment
                        // failure compensation). Controller enforces X-Internal-Token.
                        .requestMatchers(HttpMethod.PATCH, "/events/*/availability/release").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setContentType("application/json");
                            response.setStatus(401);
                            response.getWriter().write(
                                    "{\"code\":\"401 UNAUTHORIZED\",\"message\":\"Invalid token\",\"data\":null}");
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setContentType("application/json");
                            response.setStatus(403);
                            response.getWriter().write(
                                    "{\"code\":\"403 FORBIDDEN\",\"message\":\"Forbidden - you do not have the required role (EVENT_ORGANIZER or SUPER_ADMIN)\",\"data\":null}");
                        })
                )
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                // Static-token auth for the Prometheus scraper on /actuator/prometheus
                // (see MetricsScrapeAuthFilter). No-ops for every other request.
                .addFilterBefore(metricsScrapeAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
