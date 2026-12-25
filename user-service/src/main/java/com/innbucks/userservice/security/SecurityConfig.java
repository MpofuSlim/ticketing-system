package com.innbucks.userservice.security;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.util.HashMap;
import java.util.Map;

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
                .headers(headers -> headers
                        .frameOptions(frame -> frame.sameOrigin())
                )
                .authorizeHttpRequests(auth -> auth
                        // Preflight must be allowed unauthenticated, otherwise the
                        // browser's CORS check fails before the real request runs.
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // Service-to-service tenant lookup. Authenticated by the
                        // shared X-Internal-Token header checked inside
                        // InternalTenantLookupController, not a user JWT — and
                        // blocked at the gateway edge (user-internal-deny route)
                        // so it's only reachable pod-to-pod. Must precede the
                        // catch-all authenticated() rule below.
                        .requestMatchers("/users/internal/**").permitAll()
                        // DTX device security's partner endpoints: the broker's
                        // login results / ticket redemption and the *569# USSD
                        // service. Authenticated by each partner's own x-api-key,
                        // checked inside the controller (PartnerKeyAuthorizer) —
                        // NOT a user JWT, so Spring Security must let them through
                        // or every call 401s before the key is even read. Unlike
                        // /users/internal/** these are edge-REACHABLE on purpose:
                        // both callers live outside the cluster (gateway route
                        // device-security-partner-route, IP-limited, fail-safe).
                        .requestMatchers("/device-security/**").permitAll()
                        // Sales-agent portal invite (V56): the link's three public
                        // calls, by exact path and POST only. The token in the body
                        // IS the credential. /auth/** below covers them too; named
                        // here so a later narrowing of that rule cannot lock the
                        // invite page out (JwtFilter already skips /auth).
                        .requestMatchers(HttpMethod.POST, "/auth/sales-agent-invite/inspect",
                                "/auth/sales-agent-invite/phone-code", "/auth/sales-agent-invite/accept").permitAll()
                        // Public auth endpoints
                        .requestMatchers("/auth/**").permitAll()
                        // Public cell-lookup (step 7 — the mobile app calls
                        // /cells/lookup at signup/first login to learn which
                        // cell hosts its MSISDN). No auth, no PII echoed.
                        .requestMatchers("/cells/**").permitAll()
                        // Swagger UI
                        .requestMatchers("/swagger-ui/**").permitAll()
                        .requestMatchers("/swagger-ui.html").permitAll()
                        .requestMatchers("/v3/api-docs/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        // Everything else requires authentication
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

    @Bean
    public PasswordEncoder passwordEncoder() {
        // A02: hash NEW passwords with Argon2id (OWASP-recommended), while keeping
        // every existing hash verifiable. New hashes are stored prefixed ("{argon2}");
        // the DelegatingPasswordEncoder routes verification by prefix, and
        // setDefaultPasswordEncoderForMatches handles the legacy UNPREFIXED BCrypt
        // hashes already in the DB (written by the previous new BCryptPasswordEncoder()).
        // A legacy user transparently upgrades to Argon2id the next time their
        // password is set/changed — so existing logins are never broken.
        Map<String, PasswordEncoder> encoders = new HashMap<>();
        encoders.put("argon2", Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8());
        encoders.put("bcrypt", new BCryptPasswordEncoder());
        DelegatingPasswordEncoder delegating = new DelegatingPasswordEncoder("argon2", encoders);
        delegating.setDefaultPasswordEncoderForMatches(new BCryptPasswordEncoder());
        return delegating;
    }
}
