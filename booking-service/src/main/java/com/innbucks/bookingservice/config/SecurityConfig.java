package com.innbucks.bookingservice.config;

import com.innbucks.bookingservice.security.JwtFilter;
import com.innbucks.bookingservice.security.MetricsScrapeAuthFilter;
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
                        // NOTE: /bookings/confirmation/** and /bookings/phone/** are
                        // deliberately NOT permitAll — both return another customer's
                        // full PII + the scannable ticket QR keyed on a low-entropy
                        // identifier, so they fall through to anyRequest().authenticated()
                        // and the controller owner-scopes each to the caller's JWT
                        // identity (OWASP A01 / BOLA fix). Do NOT re-add a permitAll here.
                        // Public booking lookup by id — same bearer-credential model as
                        // the hosted ticket-QR endpoint (UUID is the access token) but a
                        // TRIMMED, PII-free DTO. Distinct path from the authenticated
                        // GET /bookings/{id} above so the access model is explicit at the URL.
                        //
                        // CAVEAT — this prefix now also covers GET
                        // /bookings/public/phone/{phoneNumber} (the mobile app's ticket
                        // wallet), and that one does NOT fit the model described above.
                        // Its key is a phone number, not an unguessable UUID: ~20 bits of
                        // entropy vs 122, i.e. enumerable. So it is the one path under
                        // this prefix where "the URL is the credential" is FALSE, and an
                        // enumerating caller harvests the scannable QR — a bearer
                        // instrument for entry. It ships this way deliberately for
                        // staging, with the DTO kept PII-free and a gateway IP rate limit
                        // as the only brake.
                        //
                        // A planned X-Api-Key does NOT resolve this: an app-shipped key is
                        // extractable and, being identical across installs, cannot scope a
                        // read to one customer. Closing it needs a credential bound to the
                        // phone number itself — user-service's existing OTP pair issuing a
                        // short-lived number-scoped token. When that lands, move the path
                        // OFF this permitAll rather than widening the rule further.
                        //
                        // The note above still stands unchanged for /bookings/phone/** and
                        // /bookings/confirmation/**: those return full PII and remain
                        // authenticated + owner-scoped. Do NOT permitAll them.
                        .requestMatchers(HttpMethod.GET, "/bookings/public/**").permitAll()
                        // The signed-in ticket wallet. It must be matched BEFORE
                        // the public ticket-artifact permit below: as a pattern,
                        // /bookings/*/tickets/** also matches /bookings/me/tickets,
                        // which would serve it with no session at all.
                        .requestMatchers(HttpMethod.GET, "/bookings/me/**").authenticated()
                        // Public ticket artifacts (QR PNG + HTML view page) linked
                        // from the confirmation email/WhatsApp — opened with no app
                        // session. Bearer-instrument model: the unguessable booking
                        // UUID is the access control; TicketRenderingService only
                        // renders CONFIRMED bookings. NOT under /bookings/internal/**,
                        // so it routes through the public gateway normally.
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/bookings/*/tickets/**").permitAll()
                        // One ticket's page and QR, for its holder (a named guest's
                        // email links here). Keyed by the ticket's own UUID, the same
                        // bearer model; the exact three paths, nothing wider.
                        .requestMatchers(HttpMethod.GET, "/bookings/tickets/*",
                                "/bookings/tickets/*/qr", "/bookings/tickets/*/qr.png").permitAll()
                        // The same pages by link token (V31), the links every message
                        // carries now: the buyer's view and page, a holder's page and
                        // a ticket's QR. The token is the access control; the exact
                        // paths, nothing wider. (The QR's /brand alias rides /brand/**.)
                        .requestMatchers(HttpMethod.GET, "/bookings/view/*", "/bookings/view/*/tickets",
                                "/bookings/ticket/*", "/bookings/ticket/*/qr",
                                "/bookings/ticket/*/qr.png").permitAll()
                        // Brand assets — public PNGs served from classpath:/static/brand/
                        // (e.g. /brand/innbucks-logo.png) for the FE's WhatsApp templates,
                        // HTML emails, etc. Same anonymous-public model as the ticket QR.
                        // SecurityFilterChain + the gateway brand-assets-route both
                        // permit this path; Spring's static-resource handler serves the
                        // file from the booking-service jar.
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/brand/**").permitAll()
                        // A01: the active-counts reads moved under
                        // /bookings/internal/** (GET permitAll below + X-Internal-Token
                        // check in the controller + gateway edge-deny) so they are no
                        // longer anonymously enumerable. Do NOT re-add a public
                        // permitAll for /bookings/active-counts here.
                        .requestMatchers(HttpMethod.POST, "/bookings").permitAll()
                        // The public currency quote (TIC-180): what an event costs in
                        // USD and ZWG, display only. Exact shape only.
                        .requestMatchers(HttpMethod.GET, "/bookings/currencies/*").permitAll()
                        // The on-sale queue (TIC-52): guests join and poll with no
                        // session; the queue token is the credential. Exact shape only.
                        .requestMatchers(HttpMethod.POST, "/bookings/queue/*").permitAll()
                        .requestMatchers(HttpMethod.GET, "/bookings/queue/*").permitAll()
                        // A guest checkout checks a promo code before it books, as
                        // anonymously as it books. Only this exact path: the
                        // organizer's /bookings/promo-codes endpoints stay authenticated.
                        .requestMatchers(HttpMethod.POST, "/bookings/promo-codes/check").permitAll()
                        // The partner yes/no ticket check: no session, its own
                        // X-Api-Key checked in TicketCheckController. Exact path only.
                        .requestMatchers(HttpMethod.POST, "/bookings/ticket-check").permitAll()
                        // A buyer with no session asks for the refund a postponement
                        // offered by their booking link token (TIC-58), which only the
                        // buyer is ever given. Exact shape only; the session route
                        // POST /bookings/{id}/postponement-refund stays authenticated.
                        .requestMatchers(HttpMethod.POST, "/bookings/view/*/postponement-refund").permitAll()
                        // The same refund from the buyer's ticket page (TIC-128): a
                        // confirm page and its HTML form, the link token the credential.
                        .requestMatchers(HttpMethod.GET, "/bookings/view/*/refund").permitAll()
                        .requestMatchers(HttpMethod.POST, "/bookings/view/*/refund").permitAll()
                        // Confirm is called by payment-service after a payment.
                        // No JWT is involved — payment-service authenticates via
                        // the shared `X-Internal-Token` checked inside
                        // BookingController#confirmBooking. We permit at the
                        // Spring layer so the controller can return a clean
                        // ApiResult body instead of Spring's opaque default 401.
                        // Path is under /bookings/internal/** so the gateway's
                        // booking-internal-deny rule also blocks any public
                        // attempt (the "three files agree" contract).
                        .requestMatchers(HttpMethod.PATCH, "/bookings/internal/*/confirm").permitAll()
                        // Internal-only: event-service triggers the attendee
                        // notification fan-out here. The controller enforces the
                        // shared X-Internal-Token; we permit at the Spring layer
                        // so it can return a clean 401 body. The gateway also
                        // denies /bookings/internal/** at the edge.
                        .requestMatchers(HttpMethod.POST, "/bookings/internal/**").permitAll()
                        // S2S read for payment-service (GET /bookings/internal/{id}) —
                        // X-Internal-Token checked in the controller, denied at the
                        // gateway edge. Without this permit anyRequest().authenticated()
                        // 401s the call before the controller's token check runs (the
                        // cause of "booking-service get failed status=401").
                        .requestMatchers(HttpMethod.GET, "/bookings/internal/**").permitAll()
                        // S2S hold extension before code mint (PATCH
                        // /bookings/internal/{id}/extend-hold) — same trio:
                        // controller token check + this permit + gateway deny.
                        .requestMatchers(HttpMethod.PATCH, "/bookings/internal/**").permitAll()
                        // The public seat map and availability (TIC-41): exact shapes only;
                        // every other /seating-plans/** path stays authenticated.
                        .requestMatchers(HttpMethod.GET, "/seating-plans/events/*/public",
                                "/seating-plans/events/*/availability").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) -> {
                            res.setContentType("application/json");
                            res.setStatus(401);
                            res.getWriter().write(
                                    "{\"code\":\"401 UNAUTHORIZED\",\"message\":\"Invalid token\",\"data\":null}"
                            );
                        })
                        .accessDeniedHandler((req, res, e) -> {
                            res.setContentType("application/json");
                            res.setStatus(403);
                            res.getWriter().write(
                                    "{\"code\":\"403 FORBIDDEN\",\"message\":\"Forbidden - insufficient role\",\"data\":null}"
                            );
                        })
                )
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                // Static-token auth for the Prometheus scraper on /actuator/prometheus
                // (see MetricsScrapeAuthFilter). No-ops for every other request.
                .addFilterBefore(metricsScrapeAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
