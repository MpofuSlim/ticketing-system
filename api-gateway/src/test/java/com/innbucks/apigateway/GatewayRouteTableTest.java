package com.innbucks.apigateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Locks the gateway route table (application.yaml) down as an executable spec.
 *
 * That table is not just plumbing — it encodes security-critical, order-
 * sensitive invariants whose regression is a SILENT hole:
 *   - the edge-deny routes must be matched BEFORE their catch-all (reorder
 *     them and /events/{id}/availability/** and /loyalty/internal/** become
 *     publicly reachable again);
 *   - /payments/** is split by HTTP method into differently-sized rate-limit
 *     buckets (the write verbs get the tight money-path limit);
 *   - the /auth/** catch-all deliberately carries NO rate limiter so logins
 *     survive a Redis outage, while the abuse-prone /auth sub-routes (customer
 *     lookup/registration, and OTP request/verify — the SMS-cost surface) and
 *     every other authenticated route keep one — and those sub-routes must be
 *     matched BEFORE the catch-all;
 *   - the api-docs proxies are scoped to /v3/api-docs ONLY — a historical /**
 *     here let callers tunnel past edge-deny and the limiter.
 * A missing/renamed route is the "added an endpoint, forgot the gateway route
 * = 404 for clients" failure CLAUDE.md warns about.
 *
 * Pure introspection of the parsed RouteDefinitions — no request is issued,
 * so this needs neither Redis nor Docker and runs in every environment.
 */
@SpringBootTest
@ActiveProfiles("test")
class GatewayRouteTableTest {

    private static final List<String> EXPECTED_ROUTE_IDS = List.of(
            "auth-customer-lookup-route", "auth-customer-route", "auth-register-route",
            "auth-register-phone-code-route", "auth-gate-route",
            "auth-otp-route", "auth-exchange-route", "auth-pos-token-route", "auth-support-portal-token-route", "auth-mfa-route", "auth-password-reset-route",
            "auth-change-password-route", "auth-logout-route",
            "auth-device-security-route", "auth-staff-invite-route", "auth-sales-agent-invite-route",
            "user-auth-route", "device-security-partner-route",
            "cells-lookup-route", "user-admin-route", "user-notifications-route",
            "user-organizations-route",
            "booking-event-organizer-reports-route", "event-organizer-scanners-route",
            "event-organizer-fare-age-limits-route", "user-event-organizer-route",
            "user-internal-deny", "user-self-route",
            "event-internal-deny", "event-availability-deny", "event-uploads-route", "event-service-route",
            "event-venues-route", "event-seating-layout-images-route", "event-seating-layouts-route",
            "seat-service-seat-route", "seat-internal-deny", "seat-service-category-route",
            "booking-internal-deny", "booking-public-phone-deny", "booking-ticket-check-route",
            "booking-queue-join-route", "booking-queue-check-route", "booking-create-route",
            "booking-box-office-route",
            "booking-service-route", "booking-invoices-route", "booking-tickets-route",
            "booking-seating-public-route", "booking-seating-plans-route",
            "scans-route", "brand-assets-route",
            "payment-internal-deny", "payment-service-read-route",
            "payments-innbucks-write-route", "ecocash-notify-write-route",
            "paynow-result-write-route", "payment-otp-write-route",
            "payment-create-route", "payment-service-write-route",
            "loyalty-internal-deny", "loyalty-partner-registration-route",
            "loyalty-session-refresh-route", "loyalty-voucher-partner-route", "loyalty-service-route",
            "marketplace-internal-deny", "marketplace-service-route",
            "loans-forgot-password-deny", "loans-service-route",
            "user-service-proxy-route", "event-service-proxy-route",
            "seat-service-proxy-route", "booking-service-proxy-route",
            "payment-service-proxy-route", "loyalty-service-proxy-route",
            "marketplace-service-proxy-route", "loans-service-proxy-route");

    // Single-prefix routes whose loss or typo = a silent 404 for real clients.
    // Map.of caps at 10 entries — switched to Map.ofEntries when we added
    // user-event-organizer-route and booking-tickets-route.
    private static final Map<String, String> SERVICE_PREFIXES = Map.ofEntries(
            Map.entry("user-auth-route", "/auth/**"),
            Map.entry("device-security-partner-route", "/device-security/**"),
            Map.entry("user-admin-route", "/admin/**"),
            Map.entry("user-notifications-route", "/notifications/**"),
            Map.entry("user-organizations-route", "/organizations/**"),
            Map.entry("user-event-organizer-route", "/event-organizer/**"),
            Map.entry("booking-event-organizer-reports-route", "/event-organizer/reports/**"),
            Map.entry("event-organizer-scanners-route", "/event-organizer/scanners/**"),
            Map.entry("event-organizer-fare-age-limits-route", "/event-organizer/fare-age-limits"),
            Map.entry("user-self-route", "/users/**"),
            Map.entry("event-service-route", "/events/**"),
            Map.entry("event-venues-route", "/venues/**"),
            Map.entry("event-seating-layouts-route", "/seating-layouts/**"),
            Map.entry("seat-service-seat-route", "/seats/**"),
            Map.entry("seat-service-category-route", "/seat-categories/**"),
            Map.entry("booking-service-route", "/bookings/**"),
            Map.entry("booking-invoices-route", "/invoices/**"),
            Map.entry("booking-tickets-route", "/tickets/**"),
            Map.entry("booking-seating-plans-route", "/seating-plans/**"),
            Map.entry("scans-route", "/scans/**"),
            Map.entry("loyalty-service-route", "/loyalty/**"),
            Map.entry("marketplace-service-route", "/marketplace/**"),
            Map.entry("loans-service-route", "/lending/**"));

    private static final List<String> RATE_LIMITED_ROUTES = List.of(
            "auth-customer-lookup-route", "auth-customer-route", "auth-register-route",
            "auth-register-phone-code-route", "auth-gate-route",
            "auth-otp-route", "auth-exchange-route", "auth-pos-token-route", "auth-support-portal-token-route", "auth-mfa-route", "auth-password-reset-route",
            "auth-change-password-route", "auth-logout-route",
            "auth-device-security-route", "auth-staff-invite-route", "auth-sales-agent-invite-route",
            "device-security-partner-route",
            "user-admin-route", "user-notifications-route", "user-organizations-route",
            "user-event-organizer-route", "booking-event-organizer-reports-route",
            "event-organizer-scanners-route", "event-organizer-fare-age-limits-route",
            "user-self-route", "event-uploads-route", "event-service-route", "event-venues-route",
            "event-seating-layout-images-route", "event-seating-layouts-route",
            "seat-service-seat-route", "seat-service-category-route",
            "booking-ticket-check-route",
            "booking-queue-join-route", "booking-queue-check-route", "booking-create-route",
            "booking-box-office-route",
            "booking-service-route", "booking-invoices-route", "booking-tickets-route",
            "booking-seating-public-route", "booking-seating-plans-route",
            "scans-route", "brand-assets-route",
            "payment-service-read-route", "payments-innbucks-write-route",
            "ecocash-notify-write-route", "paynow-result-write-route", "payment-otp-write-route",
            "payment-create-route", "payment-service-write-route",
            "loyalty-partner-registration-route", "loyalty-session-refresh-route",
            "loyalty-voucher-partner-route",
            "loyalty-service-route", "marketplace-service-route", "loans-service-route");

    private static final List<String> API_DOCS_PROXY_ROUTES = List.of(
            "user-service-proxy-route", "event-service-proxy-route",
            "seat-service-proxy-route", "booking-service-proxy-route",
            "payment-service-proxy-route", "loyalty-service-proxy-route",
            "marketplace-service-proxy-route", "loans-service-proxy-route");

    // OWASP A04: the SMS-cost / payment abuse surfaces that MUST keep throttling
    // when Redis is down, so they are pinned to the in-memory-fallback limiter
    // (@resilientRedisRateLimiter) rather than RedisRateLimiter's fail-open one.
    private static final List<String> RESILIENT_LIMITED_ROUTES = List.of(
            "auth-register-route", "auth-otp-route", "auth-password-reset-route",
            // A password hash for every try, and several writes for every
            // sign-out: the address is the only key the edge has for them.
            "auth-change-password-route", "auth-logout-route",
            // Sends a real SMS (the code that adds a business to an app account).
            "auth-register-phone-code-route",
            // Sends a real SMS and mints a gate-only session (the Organizer
            // app's phone sign-in for gate scanners).
            "auth-gate-route",
            // Unauthenticated and redeems a single-use credential (V44): its
            // per-IP cap must hold during a Redis outage.
            "auth-staff-invite-route",
            // The same for the sales-agent portal invite (V56), whose
            // phone-code call also sends an SMS.
            "auth-sales-agent-invite-route",
            // Unauthenticated and session-minting: the per-IP cap is the only
            // brake on hammering the replay guard and the find-or-create write.
            "auth-exchange-route",
            // Unauthenticated and session-minting from a POS API key (V51): the
            // per-IP cap is the only brake on guessing keys.
            "auth-pos-token-route",
            // The same for the bank support portal's token (FC-61): the
            // per-IP cap is the only brake on guessing the portal key.
            "auth-support-portal-token-route",
            "payment-service-read-route", "payments-innbucks-write-route",
            "ecocash-notify-write-route", "paynow-result-write-route", "payment-otp-write-route",
            "payment-create-route", "payment-service-write-route",
            // Same hazard again: an edge-reachable machine endpoint whose
            // shared-key auth mode is brute-forceable. A fail-OPEN limiter would
            // remove the only cap on guessing that key during a Redis outage.
            "loyalty-partner-registration-route",
            // And again: an unauthenticated endpoint that accepts a secret in
            // its body. The limiter is the only thing capping how fast refresh
            // tokens can be guessed.
            "loyalty-session-refresh-route",
            // The partner voucher API (InnRewards V62): signed machine calls with
            // no Authorization header. Loyalty refuses them anyway while Redis
            // is down, so keeping the cap costs the partner nothing.
            "loyalty-voucher-partner-route",
            // DTX device security: the app-facing surface sends real OTPs (SMS
            // cost), and the partner surface is shared-key authenticated — the
            // loyalty-partner-registration hazard exactly.
            "auth-device-security-route", "device-security-partner-route",
            // The partner ticket check: shared-key authenticated, so the
            // limiter is the only cap on guessing the key.
            "booking-ticket-check-route",
            // Creating a booking: public, holds stock, and is what an EcoCash
            // PIN prompt is sent for.
            "booking-create-route",
            // A counter sale: holds stock and messages the buyer at once.
            "booking-box-office-route",
            // Up to 15 MB a request to receive and store.
            "event-uploads-route",
            // Joining the on-sale queue (TIC-52): public, takes a phone.
            "booking-queue-join-route");

    @Autowired
    RouteDefinitionLocator locator;

    @Autowired
    RouteLocator matching;

    private List<RouteDefinition> routes() {
        return Objects.requireNonNull(locator.getRouteDefinitions().collectList().block());
    }

    private RouteDefinition route(String id) {
        return routes().stream().filter(r -> id.equals(r.getId())).findFirst()
                .orElseThrow(() -> new AssertionError("route not defined: " + id));
    }

    private List<String> orderedIds() {
        return routes().stream().map(RouteDefinition::getId).toList();
    }

    private List<String> predicateArgs(String id, String predicateName) {
        return route(id).getPredicates().stream()
                .filter(p -> predicateName.equals(p.getName()))
                .flatMap(p -> p.getArgs().values().stream())
                .toList();
    }

    private List<String> filterNames(String id) {
        return route(id).getFilters().stream().map(FilterDefinition::getName).toList();
    }

    @Test
    void exactlyTheExpectedRoutesAreDefined() {
        // containsExactlyInAnyOrder fails on BOTH a missing route (silent 404)
        // and an unexpected new one (forces a conscious update here).
        assertThat(orderedIds()).containsExactlyInAnyOrderElementsOf(EXPECTED_ROUTE_IDS);
    }

    @Test
    void serviceRoutesTargetTheirExpectedPrefix() {
        SERVICE_PREFIXES.forEach((id, prefix) ->
                assertThat(predicateArgs(id, "Path"))
                        .as("Path predicate for %s", id)
                        .containsExactly(prefix));
        // Both payment routes share the prefix; the Method predicate splits them.
        assertThat(predicateArgs("payment-service-read-route", "Path")).containsExactly("/payments/**");
        assertThat(predicateArgs("payment-service-write-route", "Path")).containsExactly("/payments/**");
    }

    @Test
    void edgeDenyRoutesPrecedeTheirCatchAll() {
        List<String> order = orderedIds();
        assertThat(order.indexOf("event-availability-deny"))
                .as("event-availability-deny must match before /events/**")
                .isBetween(0, order.indexOf("event-service-route") - 1);
        assertThat(order.indexOf("event-internal-deny"))
                .as("event-internal-deny must match before /events/**")
                .isBetween(0, order.indexOf("event-service-route") - 1);
        assertThat(order.indexOf("loyalty-internal-deny"))
                .as("loyalty-internal-deny must match before /loyalty/**")
                .isBetween(0, order.indexOf("loyalty-service-route") - 1);
        // marketplace-service lives in MpofuSlim/market-place; its internal
        // S2S surface (/marketplace/internal/orders/*) must be edge-denied
        // before the /marketplace/** catch-all or it becomes internet-reachable
        // (the cross-repo three-files-must-agree leg).
        assertThat(order.indexOf("marketplace-internal-deny"))
                .as("marketplace-internal-deny must match before /marketplace/**")
                .isBetween(0, order.indexOf("marketplace-service-route") - 1);
        // loans' anonymous forgot-password replaces a password it cannot
        // deliver in the cell; behind the /lending/** catch-all it would be a
        // one-request lockout of any known username.
        assertThat(order.indexOf("loans-forgot-password-deny"))
                .as("loans-forgot-password-deny must match before /lending/**")
                .isBetween(0, order.indexOf("loans-service-route") - 1);
        assertThat(order.indexOf("user-internal-deny"))
                .as("user-internal-deny must match before /users/**")
                .isBetween(0, order.indexOf("user-self-route") - 1);
        assertThat(order.indexOf("seat-internal-deny"))
                .as("seat-internal-deny must match before /seat-categories/**")
                .isBetween(0, order.indexOf("seat-service-category-route") - 1);
        assertThat(order.indexOf("booking-internal-deny"))
                .as("booking-internal-deny must match before /bookings/**")
                .isBetween(0, order.indexOf("booking-service-route") - 1);
        assertThat(order.indexOf("payment-internal-deny"))
                .as("payment-internal-deny must match before all /payments/** routes")
                .isBetween(0, Math.min(order.indexOf("payment-service-read-route"),
                        Math.min(order.indexOf("payments-innbucks-write-route"),
                                order.indexOf("payment-service-write-route"))) - 1);
        // The dedicated /payments/innbucks bucket only kicks in if SCG matches
        // it BEFORE the broader payment-service-write-route catch-all (both
        // accept POST on a /payments path). A reordering that flips them
        // silently merges /payments/innbucks back into the bearer-keyed bucket
        // and reopens the harvest/abuse window we just closed.
        assertThat(order.indexOf("payments-innbucks-write-route"))
                .as("payments-innbucks-write-route must match before the /payments/** write catch-all")
                .isBetween(0, order.indexOf("payment-service-write-route") - 1);
        // Same rule for the EcoCash notify webhook: matched after the write
        // catch-all it would fall into the bearer-keyed bucket, where the
        // gateway's unauthenticated POSTs (no bearer) each mint a per-forged-
        // header bucket — exactly the bypass the IP-keyed resolver closes.
        assertThat(order.indexOf("ecocash-notify-write-route"))
                .as("ecocash-notify-write-route must match before the /payments/** write catch-all")
                .isBetween(0, order.indexOf("payment-service-write-route") - 1);
        // And for Paynow's result URL and O'mari's code: both are posted with
        // no bearer, so under the catch-all every forged Authorization header
        // would be a fresh bucket.
        assertThat(order.indexOf("paynow-result-write-route"))
                .as("paynow-result-write-route must match before the /payments/** write catch-all")
                .isBetween(0, order.indexOf("payment-service-write-route") - 1);
        assertThat(order.indexOf("payment-otp-write-route"))
                .as("payment-otp-write-route must match before the /payments/** write catch-all")
                .isBetween(0, order.indexOf("payment-service-write-route") - 1);
        // The public ticket-wallet route is UNAUTHENTICATED and keyed on a
        // low-entropy phone number, so its tight per-IP bucket is the only thing
        // standing between a caller and a full scrape of confirmed tickets — QR
        // codes included. Matched after booking-service-route it would instead
        // land in the bearer-keyed catch-all, where a rotating garbage
        // Authorization header mints a fresh bucket per request and the cap
        // never engages.
        assertThat(order.indexOf("booking-public-phone-deny"))
                .as("booking-public-phone-deny must match before the /bookings/** catch-all")
                .isBetween(0, order.indexOf("booking-service-route") - 1);
        // Same reason for the partner ticket check: in the catch-all it would
        // share the bearer-keyed bucket, where a garbage Authorization header
        // mints a fresh bucket per guess at the key.
        assertThat(order.indexOf("booking-ticket-check-route"))
                .as("booking-ticket-check-route must match before the /bookings/** catch-all")
                .isBetween(0, order.indexOf("booking-service-route") - 1);
        // And for creating a booking: under the catch-all it would get the
        // general 50/s, keyed on an Authorization header the caller picks.
        assertThat(order.indexOf("booking-create-route"))
                .as("booking-create-route must match before the /bookings/** catch-all")
                .isBetween(0, order.indexOf("booking-service-route") - 1);
    }

    @Test
    void paynowRoutesArePostOnlyExactPaths() {
        assertThat(predicateArgs("paynow-result-write-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("paynow-result-write-route", "Path")).containsExactly("/payments/paynow/result");
        assertThat(predicateArgs("payment-otp-write-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("payment-otp-write-route", "Path")).containsExactly("/payments/{transactionId}/otp");
    }

    @Test
    void paynowResultRouteIsSizedForAllOfPaynowFromOneAddress() {
        // Every customer's update comes from Paynow's own servers, so this one
        // IP bucket carries the whole cell's Paynow traffic, and after a booking
        // is confirmed it is the ONLY channel a refund or dispute arrives on.
        // EcoCash's notify bucket (5/s, burst 20) is fine there because its
        // poller is the authority; copied here it 429s a reversal during an
        // on-sale until Paynow gives up resending.
        var args = route("paynow-result-write-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .findFirst().orElseThrow().getArgs();
        assertThat(args.get("key-resolver")).contains("paymentsInnbucksIpKeyResolver");
        // The defaults, as bound (PAYMENTS_PAYNOW_RESULT_RATE_LIMIT_* override them).
        assertThat(args.get("redis-rate-limiter.replenishRate")).isEqualTo("50");
        assertThat(args.get("redis-rate-limiter.burstCapacity")).isEqualTo("500");
        assertThat(usesResilientLimiter("paynow-result-write-route"))
                .as("must fail SAFE: a Redis outage must not open a public endpoint to unlimited calls")
                .isTrue();
    }

    @Test
    void ticketCheckRouteIsPostOnlyExactPathIpKeyedAndFailsSafe() {
        assertThat(predicateArgs("booking-ticket-check-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("booking-ticket-check-route", "Path"))
                .containsExactly("/bookings/ticket-check");
        boolean ipKeyed = route("booking-ticket-check-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .flatMap(f -> f.getArgs().values().stream())
                .anyMatch(v -> v != null && v.contains("preAuthIpKeyResolver"));
        assertThat(ipKeyed)
                .as("must key on IP, never the attacker-controlled Authorization header")
                .isTrue();
        assertThat(usesResilientLimiter("booking-ticket-check-route"))
                .as("must fail SAFE: a Redis outage must not remove the only cap on guessing the key")
                .isTrue();
    }

    @Test
    void uploadsToEventService_haveALimitOfTheirOwn_perSession() {
        assertThat(predicateArgs("event-uploads-route", "Path"))
                .containsExactly("/events/**", "/seating-layouts/**");
        assertThat(predicateArgs("event-uploads-route", "Method")).containsExactly("POST", "PUT");
        List<String> header = predicateArgs("event-uploads-route", "Header");
        assertThat(header).first().isEqualTo("Content-Type");
        // Whatever Tomcat and Spring read as an upload, and nothing else on those paths.
        assertThat("multipart/form-data; boundary=----WebKitFormBoundaryA1").matches(header.get(1));
        assertThat("Multipart/Mixed; boundary=x").matches(header.get(1));
        assertThat("application/json").doesNotMatch(header.get(1));
        assertThat("application/x-www-form-urlencoded").doesNotMatch(header.get(1));

        var args = route("event-uploads-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .findFirst().orElseThrow().getArgs();
        assertThat(args.get("key-resolver")).contains("@gatewayKeyResolver");
        assertThat(args.get("redis-rate-limiter.replenishRate")).isEqualTo("2");
        assertThat(args.get("redis-rate-limiter.burstCapacity")).isEqualTo("30");
        assertThat(usesResilientLimiter("event-uploads-route")).isTrue();

        List<String> order = orderedIds();
        assertThat(order.indexOf("event-uploads-route"))
                .as("after what is refused at the edge, before the routes with the ordinary limit")
                .isGreaterThan(order.indexOf("event-internal-deny"))
                .isGreaterThan(order.indexOf("event-availability-deny"))
                .isLessThan(order.indexOf("event-service-route"))
                .isLessThan(order.indexOf("event-seating-layouts-route"));
    }

    @Test
    void anUploadTakesTheUploadsRoute_andNothingElseDoes() {
        MediaType upload = MediaType.parseMediaType("multipart/form-data; boundary=----WebKitFormBoundaryA1");
        String layout = "/seating-layouts/5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d/versions/1";
        String event = "/events/3fa85f64-5717-4562-b3fc-2c963f66afa6";
        assertThat(routeOf(HttpMethod.POST, "/events", upload)).isEqualTo("event-uploads-route");
        assertThat(routeOf(HttpMethod.POST, event + "/banner", upload)).isEqualTo("event-uploads-route");
        assertThat(routeOf(HttpMethod.PUT, event + "/banner", upload)).isEqualTo("event-uploads-route");
        assertThat(routeOf(HttpMethod.POST, layout + "/image", upload)).isEqualTo("event-uploads-route");
        assertThat(routeOf(HttpMethod.POST, layout + "/sections/N1/view-photo", upload))
                .isEqualTo("event-uploads-route");

        assertThat(routeOf(HttpMethod.PUT, event, MediaType.APPLICATION_JSON)).isEqualTo("event-service-route");
        assertThat(routeOf(HttpMethod.POST, event + "/activate", null)).isEqualTo("event-service-route");
        assertThat(routeOf(HttpMethod.GET, "/events", null)).isEqualTo("event-service-route");
        assertThat(routeOf(HttpMethod.PUT, layout, MediaType.APPLICATION_JSON))
                .isEqualTo("event-seating-layouts-route");
        assertThat(routeOf(HttpMethod.POST, "/events/internal/sales-window", upload))
                .as("the edge still refuses it").isEqualTo("event-internal-deny");
    }

    /** The route a request like this one takes. */
    private String routeOf(HttpMethod method, String path, MediaType contentType) {
        MockServerHttpRequest.BodyBuilder request = MockServerHttpRequest.method(method, path);
        if (contentType != null) {
            request.contentType(contentType);
        }
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        return Objects.requireNonNull(matching.getRoutes()
                .filterWhen(route -> route.getPredicate().apply(exchange)).next().block()).getId();
    }

    @Test
    void layoutImagesRouteIsGetOnlyIpKeyed_andAheadOfTheLayoutsRoute() {
        assertThat(predicateArgs("event-seating-layout-images-route", "Method")).containsExactly("GET");
        assertThat(predicateArgs("event-seating-layout-images-route", "Path"))
                .containsExactly("/seating-layouts/images/**");
        boolean ipKeyed = route("event-seating-layout-images-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .flatMap(f -> f.getArgs().values().stream())
                .anyMatch(v -> v != null && v.contains("preAuthIpKeyResolver"));
        assertThat(ipKeyed).as("anonymous readers send no bearer; key on IP").isTrue();
        List<String> order = routes().stream().map(RouteDefinition::getId).toList();
        assertThat(order.indexOf("event-seating-layout-images-route"))
                .as("must match before /seating-layouts/**")
                .isBetween(0, order.indexOf("event-seating-layouts-route") - 1);
    }

    @Test
    void seatingPublicRouteIsGetOnlyTheTwoPublicPathsIpKeyed_andAheadOfThePlansRoute() {
        assertThat(predicateArgs("booking-seating-public-route", "Method")).containsExactly("GET");
        assertThat(predicateArgs("booking-seating-public-route", "Path")).containsExactly(
                "/seating-plans/events/{eventId}/public", "/seating-plans/events/{eventId}/availability");
        boolean ipKeyed = route("booking-seating-public-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .flatMap(f -> f.getArgs().values().stream())
                .anyMatch(v -> v != null && v.contains("preAuthIpKeyResolver"));
        assertThat(ipKeyed).as("anonymous buyers send no bearer; key on IP").isTrue();
        List<String> order = routes().stream().map(RouteDefinition::getId).toList();
        assertThat(order.indexOf("booking-seating-public-route"))
                .as("must match before /seating-plans/**")
                .isBetween(0, order.indexOf("booking-seating-plans-route") - 1);
    }

    @Test
    void queueRoutes_joinIsIpKeyed_checkIsTokenKeyed_bothAheadOfTheCatchAll() {
        assertThat(predicateArgs("booking-queue-join-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("booking-queue-join-route", "Path")).containsExactly("/bookings/queue/{eventId}");
        assertThat(predicateArgs("booking-queue-check-route", "Method")).containsExactly("GET");
        assertThat(predicateArgs("booking-queue-check-route", "Path")).containsExactly("/bookings/queue/{eventId}");
        assertThat(limiterArgsContain("booking-queue-join-route", "preAuthIpKeyResolver")).isTrue();
        assertThat(limiterArgsContain("booking-queue-check-route", "queueTokenKeyResolver")).isTrue();
        List<String> order = routes().stream().map(RouteDefinition::getId).toList();
        assertThat(order.indexOf("booking-queue-join-route"))
                .isBetween(0, order.indexOf("booking-service-route") - 1);
        assertThat(order.indexOf("booking-queue-check-route"))
                .isBetween(0, order.indexOf("booking-service-route") - 1);
    }

    private boolean limiterArgsContain(String routeId, String text) {
        return route(routeId).getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .flatMap(f -> f.getArgs().values().stream())
                .anyMatch(v -> v != null && v.contains(text));
    }

    @Test
    void paymentCreateRouteIsPostOnlyExactPathIpKeyedAndFailsSafe_beforeTheWriteCatchAll() {
        // TIC-171: keyed on the Authorization header, a made-up value per
        // request had no limit at all.
        assertThat(predicateArgs("payment-create-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("payment-create-route", "Path")).containsExactly("/payments");
        var args = route("payment-create-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .findFirst().orElseThrow().getArgs();
        assertThat(args.get("key-resolver"))
                .as("must key on IP, never the caller-chosen Authorization header")
                .contains("preAuthIpKeyResolver");
        assertThat(args.get("redis-rate-limiter.replenishRate")).isEqualTo("2");
        assertThat(args.get("redis-rate-limiter.burstCapacity")).isEqualTo("20");
        assertThat(usesResilientLimiter("payment-create-route")).isTrue();
        List<String> order = routes().stream().map(RouteDefinition::getId).toList();
        assertThat(order.indexOf("payment-create-route"))
                .as("payment-create-route must match before the /payments/** write catch-all")
                .isBetween(0, order.indexOf("payment-service-write-route") - 1);
    }

    @Test
    void bookingCreateRouteIsPostOnlyExactPathIpKeyedTightAndFailsSafe() {
        assertThat(predicateArgs("booking-create-route", "Method")).containsExactly("POST");
        // Exact path: GET /bookings/{id}, the ticket pages and every other
        // /bookings/** call stay on the catch-all.
        assertThat(predicateArgs("booking-create-route", "Path")).containsExactly("/bookings");
        var args = route("booking-create-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .findFirst().orElseThrow().getArgs();
        assertThat(args.get("key-resolver"))
                .as("must key on IP, never the caller-chosen Authorization header")
                .contains("preAuthIpKeyResolver");
        // The defaults, as bound (BOOKINGS_CREATE_RATE_LIMIT_* override them):
        // the payment write route's rate, since a booking nobody can pay for
        // is only a hold.
        assertThat(args.get("redis-rate-limiter.replenishRate")).isEqualTo("1");
        assertThat(args.get("redis-rate-limiter.burstCapacity")).isEqualTo("10");
        assertThat(usesResilientLimiter("booking-create-route"))
                .as("must fail SAFE: a Redis outage must not drop the cap on new holds")
                .isTrue();
    }

    @Test
    void theBoxOfficeSellsAtAPersonsPace_perSession_andFailsSafe_beforeTheCatchAll() {
        assertThat(predicateArgs("booking-box-office-route", "Method")).containsExactly("POST");
        // Exact path: voids and the agent's own list stay on the catch-all.
        assertThat(predicateArgs("booking-box-office-route", "Path")).containsExactly("/bookings/box-office");
        var args = route("booking-box-office-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .findFirst().orElseThrow().getArgs();
        assertThat(args.get("key-resolver"))
                .as("per session: two tills behind one shop's address must not share a bucket")
                .contains("@gatewayKeyResolver");
        // The defaults, as bound (BOOKINGS_BOX_OFFICE_RATE_LIMIT_* override them).
        assertThat(args.get("redis-rate-limiter.replenishRate")).isEqualTo("2");
        assertThat(args.get("redis-rate-limiter.burstCapacity")).isEqualTo("20");
        assertThat(usesResilientLimiter("booking-box-office-route")).isTrue();
        List<String> order = orderedIds();
        assertThat(order.indexOf("booking-box-office-route"))
                .isBetween(0, order.indexOf("booking-service-route") - 1);
    }

    @Test
    void theRemovedPublicTicketWallet_isDeniedAtTheEdge() {
        // TIC-188: GET /bookings/public/phone/{phone} returned any number's
        // tickets and QR codes with no session. It is removed from
        // booking-service AND refused here, every method, so it can never be
        // reached again through the gateway.
        assertThat(route("booking-public-phone-deny").getUri()).hasToString("forward:/__edge_deny__");
        assertThat(predicateArgs("booking-public-phone-deny", "Path"))
                .containsExactly("/bookings/public/phone/**");
        assertThat(predicateArgs("booking-public-phone-deny", "Method")).isEmpty();
    }

    @Test
    void loyaltyPartnerRegistrationRouteIsIpKeyedFailsSafeAndPrecedesTheCatchAll() {
        // The channel that tells loyalty a phone's owner has proven they hold it
        // (InnRewards V40). Three properties, each guarding a different way this
        // silently becomes useless or dangerous.
        //
        // 1. ORDER. /loyalty/** is a catch-all with no Method predicate, so if
        //    this route stops preceding it the partner call still WORKS — it
        //    just quietly rides the catch-all's limiter instead. Nothing else
        //    would ever surface that, which is what makes it worth pinning.
        List<String> order = orderedIds();
        int partner = order.indexOf("loyalty-partner-registration-route");
        assertThat(partner).as("loyalty-partner-registration-route must be defined").isGreaterThanOrEqualTo(0);
        assertThat(partner)
                .as("must match before the /loyalty/** catch-all, or it inherits the bearer-keyed limiter")
                .isLessThan(order.indexOf("loyalty-service-route"));

        // 2. IP-KEYED. The catch-all's gatewayKeyResolver keys on the RAW
        //    Authorization header, which the caller controls, so a rotating
        //    garbage bearer mints a fresh bucket per request and the cap never
        //    engages. That matters more here than on most routes: in shared-key
        //    auth mode this endpoint's credential is exactly what an attacker
        //    would brute-force, and the limiter is what makes that infeasible.
        boolean ipKeyed = route("loyalty-partner-registration-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .flatMap(f -> f.getArgs().values().stream())
                .anyMatch(v -> v != null && v.contains("preAuthIpKeyResolver"));
        assertThat(ipKeyed)
                .as("must key on IP, never the caller-controlled Authorization header")
                .isTrue();
        assertThat(usesResilientLimiter("loyalty-partner-registration-route"))
                .as("must fail SAFE — a Redis outage must not lift the cap on key guessing")
                .isTrue();

        // 3. SCOPE. POST and the exact path only. A widened predicate here would
        //    pull the rest of /loyalty/partner (or other methods) onto a route
        //    shaped for one specific machine call.
        assertThat(predicateArgs("loyalty-partner-registration-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("loyalty-partner-registration-route", "Path"))
                .containsExactly("/loyalty/partner/registrations");
        assertThat(route("loyalty-partner-registration-route").getUri())
                .as("targets loyalty-service by Eureka name, like every other service route")
                .hasToString("lb://loyalty-service");
    }

    @Test
    void loyaltySessionRefreshRouteIsIpKeyedFailsSafeAndPrecedesTheCatchAll() {
        // The two calls that renew a customer's loyalty session without a second
        // SMS OTP (InnRewards V43). They are the only /loyalty/** paths reachable
        // WITHOUT an Authorization header — their credential is the refresh token
        // in the body — which is exactly what makes each assertion below matter.
        //
        // 1. ORDER. /loyalty/** is a catch-all, so losing this route's precedence
        //    does not break the call: it quietly rides the catch-all's
        //    bearer-keyed limiter instead. Nothing else would surface that.
        List<String> order = orderedIds();
        int refresh = order.indexOf("loyalty-session-refresh-route");
        assertThat(refresh).as("loyalty-session-refresh-route must be defined").isGreaterThanOrEqualTo(0);
        assertThat(refresh)
                .as("must match before the /loyalty/** catch-all, or it inherits the bearer-keyed limiter")
                .isLessThan(order.indexOf("loyalty-service-route"));

        // 2. IP-KEYED and fail-SAFE. gatewayKeyResolver keys on the raw
        //    Authorization header, which these callers do not send — so under
        //    the catch-all the whole internet would share one bucket keyed on
        //    the empty string, or an attacker would mint a fresh bucket per
        //    request with a rotating garbage bearer. The limiter is the only
        //    thing capping how fast refresh tokens can be guessed, so it must
        //    also keep throttling when Redis is down.
        boolean ipKeyed = route("loyalty-session-refresh-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .flatMap(f -> f.getArgs().values().stream())
                .anyMatch(v -> v != null && v.contains("preAuthIpKeyResolver"));
        assertThat(ipKeyed)
                .as("must key on IP — these callers send no Authorization header at all")
                .isTrue();
        assertThat(usesResilientLimiter("loyalty-session-refresh-route"))
                .as("must fail SAFE — a Redis outage must not lift the cap on token guessing")
                .isTrue();

        // 3. SCOPE. POST and the two exact paths. Widening this would pull the
        //    rest of /loyalty/session onto an unauthenticated route's shape —
        //    most importantly the sibling /loyalty/session/exchange, which DOES
        //    require a phone-scoped bearer and must not be listed here.
        assertThat(predicateArgs("loyalty-session-refresh-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("loyalty-session-refresh-route", "Path"))
                .containsExactlyInAnyOrder("/loyalty/session/refresh", "/loyalty/session/logout");
        assertThat(route("loyalty-session-refresh-route").getUri())
                .as("targets loyalty-service by Eureka name, like every other service route")
                .hasToString("lb://loyalty-service");
    }

    @Test
    void loyaltyVoucherPartnerRouteIsIpKeyedFailsSafeAndPrecedesTheCatchAll() {
        // The partner voucher API (InnRewards V62): the InnBucks middleware's
        // signed generate / inquire / redeem calls. The JWS is in the body and
        // no Authorization header is sent, so under the /loyalty/** catch-all
        // every caller would share the empty-string bucket.
        List<String> order = orderedIds();
        int partner = order.indexOf("loyalty-voucher-partner-route");
        assertThat(partner).as("loyalty-voucher-partner-route must be defined").isGreaterThanOrEqualTo(0);
        assertThat(partner)
                .as("must match before the /loyalty/** catch-all, or it inherits the bearer-keyed limiter")
                .isLessThan(order.indexOf("loyalty-service-route"));

        boolean ipKeyed = route("loyalty-voucher-partner-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .flatMap(f -> f.getArgs().values().stream())
                .anyMatch(v -> v != null && v.contains("preAuthIpKeyResolver"));
        assertThat(ipKeyed).as("must key on IP: these calls send no Authorization header").isTrue();
        assertThat(usesResilientLimiter("loyalty-voucher-partner-route"))
                .as("must fail SAFE, like every other machine route")
                .isTrue();

        // POST and the three exact paths. A prefix here would pull the rest of
        // /loyalty/partner (the registrations route included) onto this shape.
        assertThat(predicateArgs("loyalty-voucher-partner-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("loyalty-voucher-partner-route", "Path")).containsExactlyInAnyOrder(
                "/loyalty/partner/vouchers/generate", "/loyalty/partner/vouchers/inquire",
                "/loyalty/partner/vouchers/redeem");
        assertThat(route("loyalty-voucher-partner-route").getUri()).hasToString("lb://loyalty-service");
    }

    @Test
    void organizerReportsRoutePrecedesUserEventOrganizerCatchAll() {
        // /event-organizer/reports/** is owned by booking-service, but the
        // broader /event-organizer/** catch-all targets user-service. The
        // more-specific reports route MUST be matched first or organizer
        // financial reports would be (mis)routed to user-service -> 404.
        List<String> order = orderedIds();
        int reports = order.indexOf("booking-event-organizer-reports-route");
        int catchAll = order.indexOf("user-event-organizer-route");
        assertThat(reports).as("booking-event-organizer-reports-route must be defined").isGreaterThanOrEqualTo(0);
        assertThat(reports)
                .as("booking-event-organizer-reports-route must precede the /event-organizer/** catch-all")
                .isLessThan(catchAll);
        assertThat(route("booking-event-organizer-reports-route").getUri())
                .hasToString("lb://booking-service");
    }

    @Test
    void scannersRoutePrecedesUserEventOrganizerCatchAll() {
        // The super-app scanners (event-service V14) live under /event-organizer
        // beside user-service's team members. Matched after the catch-all, every
        // scanner call would reach user-service and 404.
        List<String> order = orderedIds();
        int scanners = order.indexOf("event-organizer-scanners-route");
        assertThat(scanners).as("event-organizer-scanners-route must be defined").isGreaterThanOrEqualTo(0);
        assertThat(scanners)
                .as("event-organizer-scanners-route must precede the /event-organizer/** catch-all")
                .isLessThan(order.indexOf("user-event-organizer-route"));
        assertThat(route("event-organizer-scanners-route").getUri()).hasToString("lb://event-service");
    }

    @Test
    void fareAgeLimitsRoutePrecedesUserEventOrganizerCatchAll() {
        // An organizer's fare age limits (TIC-75) live in event-service. Matched
        // after the catch-all, every call would reach user-service and 404.
        List<String> order = orderedIds();
        int limits = order.indexOf("event-organizer-fare-age-limits-route");
        assertThat(limits).as("event-organizer-fare-age-limits-route must be defined").isGreaterThanOrEqualTo(0);
        assertThat(limits)
                .as("event-organizer-fare-age-limits-route must precede the /event-organizer/** catch-all")
                .isLessThan(order.indexOf("user-event-organizer-route"));
        assertThat(route("event-organizer-fare-age-limits-route").getUri()).hasToString("lb://event-service");
    }

    /**
     * Customer support (user-service V45/V46) adds no route of its own: every
     * /admin/support/** path must be matched FIRST by user-admin-route — the
     * bearer-keyed, rate-limited route to user-service — never by an earlier
     * route that would send it elsewhere or past the limiter.
     */
    @Test
    void adminSupportRidesUserAdminRoute() {
        org.springframework.web.util.pattern.PathPatternParser parser =
                new org.springframework.web.util.pattern.PathPatternParser();
        for (String path : List.of("/admin/support/customers/search", "/admin/support/console-users/1042",
                "/admin/support/console-users/1042/mfa/reset")) {
            org.springframework.http.server.PathContainer container =
                    org.springframework.http.server.PathContainer.parsePath(path);
            String first = routes().stream()
                    .filter(r -> r.getPredicates().stream()
                            .filter(p -> "Path".equals(p.getName()))
                            .flatMap(p -> p.getArgs().values().stream())
                            .anyMatch(pattern -> parser.parse(pattern).matches(container)))
                    .findFirst().map(RouteDefinition::getId).orElse(null);
            assertThat(first).as(path).isEqualTo("user-admin-route");
        }
        assertThat(route("user-admin-route").getUri()).hasToString("lb://user-service");
        assertThat(filterNames("user-admin-route")).contains("RequestRateLimiter");
    }

    @Test
    void edgeDenyRoutesForwardToTheDenyHandler() {
        assertThat(route("event-availability-deny").getUri()).hasToString("forward:/__edge_deny__");
        assertThat(route("loyalty-internal-deny").getUri()).hasToString("forward:/__edge_deny__");
        assertThat(route("user-internal-deny").getUri()).hasToString("forward:/__edge_deny__");
        assertThat(route("payment-internal-deny").getUri()).hasToString("forward:/__edge_deny__");
        assertThat(predicateArgs("event-availability-deny", "Path")).containsExactly("/events/*/availability/**");
        assertThat(predicateArgs("loyalty-internal-deny", "Path")).containsExactly("/loyalty/internal/**");
        assertThat(predicateArgs("user-internal-deny", "Path")).containsExactly("/users/internal/**");
        assertThat(route("booking-internal-deny").getUri()).hasToString("forward:/__edge_deny__");
        assertThat(predicateArgs("booking-internal-deny", "Path")).containsExactly("/bookings/internal/**");
        assertThat(route("seat-internal-deny").getUri()).hasToString("forward:/__edge_deny__");
        assertThat(predicateArgs("seat-internal-deny", "Path")).containsExactly("/seat-categories/internal/**");
        assertThat(route("marketplace-internal-deny").getUri()).hasToString("forward:/__edge_deny__");
        assertThat(predicateArgs("marketplace-internal-deny", "Path")).containsExactly("/marketplace/internal/**");
        assertThat(route("loans-forgot-password-deny").getUri()).hasToString("forward:/__edge_deny__");
        assertThat(predicateArgs("loans-forgot-password-deny", "Path"))
                .containsExactly("/lending/*/auth/forgot-password", "/lending/*/auth/forgot-password/");
    }

    @Test
    void brandAssetsRouteTargetsBookingServiceAtBrandPrefix() {
        // /brand/** is a public static-asset path served by booking-service from
        // classpath:/static/brand/. Pinned so a typo in the predicate (or the
        // route silently being deleted) surfaces as a route-table test failure
        // instead of a runtime 404 the FE only notices in WhatsApp / email.
        assertThat(route("brand-assets-route").getUri()).hasToString("lb://booking-service");
        assertThat(predicateArgs("brand-assets-route", "Path")).containsExactly("/brand/**");
    }

    @Test
    void loansRoutesTargetLoansServiceAndItsDocsStayBehindTheSwaggerGate() {
        // loans-service lives in MpofuSlim/innbucks-loans. Both routes resolve
        // through the fleet discovery map (FleetServiceMapTest pins the entry
        // and its k8s Service).
        assertThat(route("loans-service-route").getUri()).hasToString("lb://loans-service");
        assertThat(route("loans-service-proxy-route").getUri()).hasToString("lb://loans-service");
        // The docs segment must end in -service: SwaggerSecurityConfig gates
        // /*-service/v3/api-docs, so a prefix like /lending-docs would serve
        // the loans spec with no Basic login (and not 404 it under prod).
        assertThat(predicateArgs("loans-service-proxy-route", "Path"))
                .containsExactly("/loans-service/v3/api-docs", "/loans-service/v3/api-docs/**");
    }

    @Test
    void loansForgotPasswordIsDeniedButTheRestOfLendingReachesLoans() {
        // forgot-password replaces the password before an SMS the cell cannot
        // deliver; it must be the deny route that answers, for any API version.
        // Sign-in and everything else still reach loans through the catch-all.
        assertThat(firstRouteMatching("/lending/v1/auth/forgot-password")).isEqualTo("loans-forgot-password-deny");
        assertThat(firstRouteMatching("/lending/v2/auth/forgot-password")).isEqualTo("loans-forgot-password-deny");
        assertThat(firstRouteMatching("/lending/v1/auth/forgot-password/")).isEqualTo("loans-forgot-password-deny");
        assertThat(firstRouteMatching("/lending/v1/auth/login")).isEqualTo("loans-service-route");
        assertThat(firstRouteMatching("/lending/v1/users/7/password-reset")).isEqualTo("loans-service-route");
    }

    private String firstRouteMatching(String path) {
        org.springframework.web.util.pattern.PathPatternParser parser =
                new org.springframework.web.util.pattern.PathPatternParser();
        org.springframework.http.server.PathContainer container =
                org.springframework.http.server.PathContainer.parsePath(path);
        return routes().stream()
                .filter(r -> r.getPredicates().stream()
                        .filter(p -> "Path".equals(p.getName()))
                        .flatMap(p -> p.getArgs().values().stream())
                        .anyMatch(pattern -> parser.parse(pattern).matches(container)))
                .findFirst().map(RouteDefinition::getId).orElse(null);
    }

    @Test
    void authSkipsRateLimiterButAuthenticatedRoutesEnforceIt() {
        assertThat(filterNames("user-auth-route"))
                .as("/auth must stay usable when Redis is down")
                .doesNotContain("RequestRateLimiter");
        // /cells/lookup is a pre-login surface (no token exists yet) — same
        // no-limiter treatment as /auth/**, and it targets /cells/**.
        assertThat(filterNames("cells-lookup-route"))
                .as("/cells lookup is pre-login and must skip the token-keyed limiter")
                .doesNotContain("RequestRateLimiter");
        assertThat(predicateArgs("cells-lookup-route", "Path")).containsExactly("/cells/**");
        RATE_LIMITED_ROUTES.forEach(id ->
                assertThat(filterNames(id)).as("rate limiter on %s", id).contains("RequestRateLimiter"));
    }

    @Test
    void authSensitiveSubRoutesPrecedeTheAuthCatchAll() {
        List<String> order = orderedIds();
        int catchAll = order.indexOf("user-auth-route");
        List.of("auth-customer-lookup-route", "auth-customer-route", "auth-register-route",
                        "auth-register-phone-code-route", "auth-gate-route", "auth-otp-route", "auth-exchange-route", "auth-pos-token-route", "auth-support-portal-token-route", "auth-mfa-route", "auth-password-reset-route",
                        "auth-change-password-route", "auth-logout-route",
                        "auth-device-security-route", "auth-staff-invite-route", "auth-sales-agent-invite-route")
                .forEach(id -> assertThat(order.indexOf(id))
                        .as("%s must match before the /auth/** catch-all", id)
                        .isBetween(0, catchAll - 1));
        // /auth/customer/send-money/** is a subset of /auth/customer/** — it
        // must be listed first or the broader route would swallow it.
        assertThat(order.indexOf("auth-customer-lookup-route"))
                .as("send-money lookup must precede the broader /auth/customer/**")
                .isLessThan(order.indexOf("auth-customer-route"));
    }

    @Test
    void authSensitiveSubRoutesTargetTheirPaths() {
        assertThat(predicateArgs("auth-customer-lookup-route", "Path"))
                .containsExactly("/auth/customer/send-money/**");
        assertThat(predicateArgs("auth-customer-route", "Path"))
                .containsExactly("/auth/customer/**");
        assertThat(predicateArgs("auth-register-route", "Path"))
                .containsExactly("/auth/register");
        // Sends an SMS: exact path, POST only (the register route is an exact
        // path too, so it never covered this one).
        assertThat(predicateArgs("auth-register-phone-code-route", "Path"))
                .containsExactly("/auth/register/phone-code");
        assertThat(predicateArgs("auth-register-phone-code-route", "Method")).containsExactly("POST");
        // The gate sign-in: two exact paths, POST only.
        assertThat(predicateArgs("auth-gate-route", "Path"))
                .containsExactly("/auth/gate/code", "/auth/gate/sign-in");
        assertThat(predicateArgs("auth-gate-route", "Method")).containsExactly("POST");
        // Exact path + POST-only: anything else added under /auth later must
        // fall through to the catch-all rather than inherit a route shaped for
        // one unauthenticated session-minting call.
        assertThat(predicateArgs("auth-exchange-route", "Path"))
                .containsExactly("/auth/exchange");
        assertThat(predicateArgs("auth-exchange-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("auth-pos-token-route", "Path"))
                .containsExactly("/auth/pos/token");
        assertThat(predicateArgs("auth-pos-token-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("auth-support-portal-token-route", "Path"))
                .containsExactly("/auth/support-portal/token");
        assertThat(predicateArgs("auth-support-portal-token-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("auth-otp-route", "Path"))
                .containsExactly("/auth/otp/**");
        assertThat(predicateArgs("auth-mfa-route", "Path"))
                .containsExactly("/auth/login/mfa", "/auth/mfa/**");
        assertThat(predicateArgs("auth-password-reset-route", "Path"))
                .containsExactly("/auth/forgot-password", "/auth/reset-password");
        // Changing a password and signing out: exact paths, POST only.
        assertThat(predicateArgs("auth-change-password-route", "Path"))
                .containsExactly("/auth/change-password");
        assertThat(predicateArgs("auth-change-password-route", "Method")).containsExactly("POST");
        assertThat(predicateArgs("auth-logout-route", "Path"))
                .containsExactly("/auth/logout");
        assertThat(predicateArgs("auth-logout-route", "Method")).containsExactly("POST");
        // DTX device security: exactly the app-facing paths, so nothing else under
        // /auth inherits a bucket sized for the whole broker's traffic.
        assertThat(predicateArgs("auth-device-security-route", "Path"))
                .containsExactly("/auth/client-service", "/auth/client-service/**", "/auth/devices",
                        "/auth/devices/**", "/auth/device/**");
        // Staff invites (V44): the two public POSTs and nothing else — a GET
        // under the prefix falls through to the catch-all and 404s upstream.
        assertThat(predicateArgs("auth-staff-invite-route", "Path"))
                .containsExactly("/auth/staff-invite/**");
        assertThat(predicateArgs("auth-staff-invite-route", "Method")).containsExactly("POST");
        // Sales-agent portal invites (V56): inspect, phone-code and accept, POST
        // only, with their own fail-safe IP bucket.
        assertThat(predicateArgs("auth-sales-agent-invite-route", "Path"))
                .containsExactly("/auth/sales-agent-invite/**");
        assertThat(predicateArgs("auth-sales-agent-invite-route", "Method")).containsExactly("POST");
        Map<String, String> limiter = route("auth-sales-agent-invite-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .findFirst().orElseThrow().getArgs();
        assertThat(limiter).containsEntry("redis-rate-limiter.replenishRate", "1")
                .containsEntry("redis-rate-limiter.burstCapacity", "5");
    }

    @Test
    void paymentRoutesAreSplitByHttpMethod() {
        assertThat(predicateArgs("payment-service-read-route", "Method")).containsExactly("GET");
        assertThat(predicateArgs("payment-service-write-route", "Method"))
                .containsExactlyInAnyOrder("POST", "PUT", "PATCH", "DELETE");
    }

    @Test
    void paymentsInnbucksWriteRouteIsIpKeyedAtPaymentsInnbucksOnly() {
        // The route exists to give the public POST /payments/innbucks call
        // (no bearer) its own IP-keyed bucket — separate from the broader
        // /payments/** bearer-keyed write route. Pin the path, the method
        // AND the resolver bean so a refactor that silently widens the path
        // or swaps the resolver fails CI instead of reopening the abuse window.
        assertThat(predicateArgs("payments-innbucks-write-route", "Path"))
                .containsExactly("/payments/innbucks");
        assertThat(predicateArgs("payments-innbucks-write-route", "Method"))
                .containsExactly("POST");
        boolean usesIpResolver = route("payments-innbucks-write-route").getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .flatMap(f -> f.getArgs().values().stream())
                .anyMatch(v -> v != null && v.contains("paymentsInnbucksIpKeyResolver"));
        assertThat(usesIpResolver)
                .as("the IP-only key resolver bean is what closes the bearer-fallback ambiguity")
                .isTrue();
    }

    @Test
    void preAuthAbuseRoutesAreIpKeyedNotBearerKeyed() {
        // OTP, MFA and forgot/reset-password are pre-auth surfaces whose
        // limiter exists to cap SMS cost / code brute force PER IP. The default
        // gatewayKeyResolver keys on the raw (unvalidated) bearer when one is
        // present, so an attacker rotating garbage Bearer headers mints a fresh
        // bucket per request and the per-IP cap never engages. Pin the
        // hardcoded-IP resolver on all three routes so a refactor that swaps
        // the resolver back fails CI instead of reopening the bypass.
        List.of("auth-otp-route", "auth-mfa-route", "auth-password-reset-route",
                "auth-change-password-route", "auth-logout-route",
                "auth-register-phone-code-route", "auth-gate-route",
                "auth-device-security-route", "auth-staff-invite-route", "auth-sales-agent-invite-route",
                "device-security-partner-route").forEach(id -> {
            boolean usesPreAuthIpResolver = route(id).getFilters().stream()
                    .filter(f -> "RequestRateLimiter".equals(f.getName()))
                    .flatMap(f -> f.getArgs().values().stream())
                    .anyMatch(v -> v != null && v.contains("preAuthIpKeyResolver"));
            assertThat(usesPreAuthIpResolver)
                    .as("%s must key its limiter by client IP (preAuthIpKeyResolver), "
                            + "never by the attacker-controlled bearer string", id)
                    .isTrue();
        });
    }

    @Test
    void apiDocsProxiesAreScopedToApiDocsOnly() {
        // Guards the documented regression: a /** predicate here would let
        // /user-service/loyalty/internal/** etc. bypass edge-deny + limiter.
        API_DOCS_PROXY_ROUTES.forEach(id -> {
            assertThat(predicateArgs(id, "Path"))
                    .as("api-docs proxy %s must expose only /v3/api-docs paths", id)
                    .isNotEmpty()
                    .allSatisfy(p -> assertThat(p).contains("/v3/api-docs"));
            assertThat(filterNames(id)).as("StripPrefix on %s", id).contains("StripPrefix");
        });
    }

    /** True if the route's RequestRateLimiter filter names @resilientRedisRateLimiter. */
    private boolean usesResilientLimiter(String id) {
        return route(id).getFilters().stream()
                .filter(f -> "RequestRateLimiter".equals(f.getName()))
                .flatMap(f -> f.getArgs().values().stream())
                .anyMatch(v -> v != null && v.contains("resilientRedisRateLimiter"));
    }

    @Test
    void smsCostAndPaymentRoutesUseTheResilientFailSafeLimiter() {
        // OWASP A04: RedisRateLimiter fails OPEN on a Redis outage, silently
        // dropping throttling. These SMS-cost (OTP/register/forgot-password) and
        // payment routes are pinned to @resilientRedisRateLimiter so a Redis
        // outage degrades to in-memory throttling instead of no throttling. A
        // regression that drops the rate-limiter arg reverts them to fail-open
        // and fails here.
        RESILIENT_LIMITED_ROUTES.forEach(id -> {
            assertThat(filterNames(id))
                    .as("resilient route %s must still carry a RequestRateLimiter", id)
                    .contains("RequestRateLimiter");
            assertThat(usesResilientLimiter(id))
                    .as("route %s must use @resilientRedisRateLimiter (fail-safe on Redis outage)", id)
                    .isTrue();
        });
    }

    @Test
    void loginAndMfaStayFailOpenToAvoidLockoutOnRedisOutage() {
        // Login (the /auth/** catch-all) carries NO limiter, and MFA — the
        // second login step — stays on the default fail-OPEN Redis limiter.
        // Both MUST NOT be routed through the fail-safe limiter: a Redis outage
        // must never throttle/lock users out mid-login.
        assertThat(filterNames("user-auth-route"))
                .as("login catch-all must have no limiter (fail-open)")
                .doesNotContain("RequestRateLimiter");
        assertThat(filterNames("auth-mfa-route"))
                .as("MFA keeps a limiter, just the fail-open Redis one")
                .contains("RequestRateLimiter");
        assertThat(usesResilientLimiter("auth-mfa-route"))
                .as("MFA must stay fail-open (default Redis limiter), not fail-safe")
                .isFalse();
        // A representative always-fail-open authenticated route stays on the
        // default limiter too — the fail-safe bucket is opt-in, not global.
        assertThat(usesResilientLimiter("booking-service-route"))
                .as("ordinary authenticated routes stay on the default Redis limiter")
                .isFalse();
    }

    // TIC-183: a registering caller has no token, and any made-up bearer used
    // to buy a fresh bucket, so sign-ups were unlimited.
    @org.junit.jupiter.api.Test
    void register_isKeyedByTheCallersAddress() {
        assertThat(limiterArgsContain("auth-register-route", "preAuthIpKeyResolver")).isTrue();
        assertThat(limiterArgsContain("auth-register-route", "gatewayKeyResolver")).isFalse();
    }
}
