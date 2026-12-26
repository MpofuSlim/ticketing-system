package com.innbucks.seatservice.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.seatservice.config.CorrelationIdPropagatingInterceptor;
import com.innbucks.seatservice.config.PooledHttpClient;
import com.innbucks.seatservice.dto.ApiResult;
import com.innbucks.seatservice.dto.CategoryActiveCountDTO;
import com.innbucks.seatservice.dto.CategoryBookingDTO;
import com.innbucks.seatservice.dto.CategoryTierCountDTO;
import com.innbucks.seatservice.service.CategoryPricing;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Thin wrapper around RestClient calling booking-service. seat-service is on
 * the analytics path only; booking-service downtime should NOT take this
 * endpoint down. {@link #fetchTicketTypes} returns an empty Optional
 * on any failure (timeout, 5xx, parsing) so the caller can degrade
 * gracefully and tell the consumer that booking data is stale.
 */
@Component
@Slf4j
public class BookingServiceClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String internalToken;

    public BookingServiceClient(
            @LoadBalanced RestClient.Builder loadBalancedRestClientBuilder,
            @Value("${booking-service.base-url:http://booking-service}") String baseUrl,
            @Value("${booking-service.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${booking-service.read-timeout-ms:5000}") int readTimeoutMs,
            @Value("${innbucks.internal-api-token}") String internalToken,
            ObjectMapper objectMapper,
            PooledHttpClient pooledHttpClient) {
        this.internalToken = internalToken;
        // Clone the load-balanced builder so "booking-service" resolves through
        // Eureka; clone() preserves the LB interceptor alongside our per-client
        // request factory and correlation-id interceptor. The factory is the
        // module's shared pool with this client's own timeouts (CLAUDE.md,
        // "Outbound HTTP clients are pooled").
        this.restClient = loadBalancedRestClientBuilder.clone()
                .baseUrl(baseUrl)
                .requestFactory(pooledHttpClient.requestFactory(connectTimeoutMs, readTimeoutMs))
                .requestInterceptor(new CorrelationIdPropagatingInterceptor())
                .build();
        this.objectMapper = objectMapper;
    }

    /**
     * Fetches the live active-booking count per category so callers can render
     * {@code availableSeats = totalSeats − count}. Returns the counts keyed by
     * categoryId; categories with no active bookings are absent from the map
     * (the caller reads a missing key as "full capacity remaining").
     *
     * <p>A01: this is the internal-only {@code GET /bookings/internal/categories/active-counts}
     * endpoint. It carries the shared {@code X-Internal-Token} (service identity,
     * never a user JWT) rather than an Authorization header — availability is
     * rendered on public category listings where there is no user token, so a
     * service-to-service credential is the only thing that works AND keeps the
     * endpoint non-anonymous. On any failure (timeout, 5xx, parse, 401) an empty
     * Optional is returned so the category read degrades to its stored mirror
     * rather than failing — never let booking-service downtime 500 a public
     * category listing.
     */
    /**
     * Tickets per price tier, keyed category → tier → (active, refunded), for
     * showing a tier's sold / remaining / SOLD_OUT. Active is PENDING +
     * CONFIRMED; refunded is reversed after payment. A tier with neither is
     * absent (read it as 0). Empty Optional on any failure,
     * like {@link #fetchActiveCountsByCategories}: the listing then shows tiers
     * without counts rather than failing. Display only — booking-service prices
     * each ticket from its own count.
     */
    public Optional<Map<UUID, Map<UUID, CategoryPricing.Sold>>> fetchTierSoldCounts(Collection<UUID> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return Optional.of(Map.of());
        }
        try {
            String body = restClient.get()
                    .uri(uriBuilder -> {
                        uriBuilder.path("/bookings/internal/categories/tier-counts");
                        for (UUID id : categoryIds) {
                            uriBuilder.queryParam("categoryIds", id.toString());
                        }
                        return uriBuilder.build();
                    })
                    .header("X-Internal-Token", internalToken)
                    .retrieve()
                    .body(String.class);
            Map<UUID, Map<UUID, CategoryPricing.Sold>> counts = new HashMap<>();
            if (body == null) {
                return Optional.of(counts);
            }
            ApiResult<List<CategoryTierCountDTO>> envelope = objectMapper.readValue(
                    body,
                    new TypeReference<ApiResult<List<CategoryTierCountDTO>>>() {}
            );
            if (envelope.getData() != null) {
                for (CategoryTierCountDTO row : envelope.getData()) {
                    if (row.getCategoryId() != null && row.getPriceTierId() != null) {
                        counts.computeIfAbsent(row.getCategoryId(), k -> new HashMap<>())
                                .put(row.getPriceTierId(), new CategoryPricing.Sold(row.getCount(), row.getRefunded()));
                    }
                }
            }
            return Optional.of(counts);
        } catch (Exception e) {
            log.warn("booking-service tier counts unavailable categoryIds={} cause={}", categoryIds, e.toString());
            return Optional.empty();
        }
    }

    /**
     * Add-ons held or sold (PENDING + CONFIRMED bookings), keyed by add-on id,
     * for the categories given (V12). An add-on with none is absent (read it as
     * 0). Empty Optional on any failure: the listing then shows add-ons without
     * counts. Display only: booking-service enforces each limit from its own
     * count, under the category's stock lock.
     */
    public Optional<Map<UUID, Long>> fetchAddOnSoldCounts(Collection<UUID> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return Optional.of(Map.of());
        }
        try {
            String body = restClient.get()
                    .uri(uriBuilder -> {
                        uriBuilder.path("/bookings/internal/categories/add-on-counts");
                        for (UUID id : categoryIds) {
                            uriBuilder.queryParam("categoryIds", id.toString());
                        }
                        return uriBuilder.build();
                    })
                    .header("X-Internal-Token", internalToken)
                    .retrieve()
                    .body(String.class);
            Map<UUID, Long> counts = new HashMap<>();
            if (body == null) {
                return Optional.of(counts);
            }
            ApiResult<List<AddOnCountRow>> envelope = objectMapper.readValue(
                    body, new TypeReference<ApiResult<List<AddOnCountRow>>>() {});
            if (envelope.getData() != null) {
                for (AddOnCountRow row : envelope.getData()) {
                    if (row.addOnId() != null) {
                        counts.put(row.addOnId(), row.count());
                    }
                }
            }
            return Optional.of(counts);
        } catch (Exception e) {
            log.warn("booking-service add-on counts unavailable categoryIds={} cause={}", categoryIds, e.toString());
            return Optional.empty();
        }
    }

    /** One row of booking-service's add-on counts. */
    public record AddOnCountRow(UUID categoryId, UUID addOnId, long count) {
    }

    public Optional<Map<UUID, Long>> fetchActiveCountsByCategories(Collection<UUID> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return Optional.of(Map.of());
        }
        try {
            String body = restClient.get()
                    .uri(uriBuilder -> {
                        uriBuilder.path("/bookings/internal/categories/active-counts");
                        for (UUID id : categoryIds) {
                            uriBuilder.queryParam("categoryIds", id.toString());
                        }
                        return uriBuilder.build();
                    })
                    .header("X-Internal-Token", internalToken)
                    .retrieve()
                    .body(String.class);
            if (body == null) {
                return Optional.of(Map.of());
            }
            ApiResult<List<CategoryActiveCountDTO>> envelope = objectMapper.readValue(
                    body,
                    new TypeReference<ApiResult<List<CategoryActiveCountDTO>>>() {}
            );
            Map<UUID, Long> counts = new HashMap<>();
            if (envelope.getData() != null) {
                for (CategoryActiveCountDTO row : envelope.getData()) {
                    if (row.getCategoryId() != null) {
                        counts.put(row.getCategoryId(), row.getCount());
                    }
                }
            }
            return Optional.of(counts);
        } catch (ResourceAccessException e) {
            log.warn("booking-service unreachable for category counts categoryIds={} cause={}",
                    categoryIds, e.toString());
            return Optional.empty();
        } catch (RestClientException e) {
            log.warn("booking-service returned an error for category counts categoryIds={} cause={}",
                    categoryIds, e.toString());
            return Optional.empty();
        } catch (Exception e) {
            log.warn("Failed to parse booking-service category counts categoryIds={} cause={}",
                    categoryIds, e.toString());
            return Optional.empty();
        }
    }

    /**
     * For each category a seating plan sells, its places and how many are
     * taken (booking-service's {@code GET /bookings/internal/categories/seating},
     * TIC-38). A category no plan sells is absent from the map. Empty on any
     * failure, like the active counts: the listing then falls back to the
     * stored mirror, and the delete guard refuses (503).
     */
    public Optional<Map<UUID, PlanSeating>> fetchSeatingByCategories(Collection<UUID> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return Optional.of(Map.of());
        }
        try {
            String body = restClient.get()
                    .uri(uriBuilder -> {
                        uriBuilder.path("/bookings/internal/categories/seating");
                        for (UUID id : categoryIds) {
                            uriBuilder.queryParam("categoryIds", id.toString());
                        }
                        return uriBuilder.build();
                    })
                    .header("X-Internal-Token", internalToken)
                    .retrieve()
                    .body(String.class);
            if (body == null) {
                return Optional.empty();
            }
            ApiResult<List<PlanSeating>> envelope = objectMapper.readValue(body,
                    new TypeReference<ApiResult<List<PlanSeating>>>() {});
            if (envelope.getData() == null) {
                return Optional.empty();
            }
            Map<UUID, PlanSeating> seating = new HashMap<>();
            for (PlanSeating row : envelope.getData()) {
                if (row.categoryId() != null) {
                    seating.put(row.categoryId(), row);
                }
            }
            return Optional.of(seating);
        } catch (Exception e) {
            log.warn("booking-service seating counts unavailable categoryIds={} cause={}", categoryIds, e.toString());
            return Optional.empty();
        }
    }

    /** One category a seating plan sells: its places and how many are taken. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PlanSeating(UUID categoryId, long places, long taken) {

        /** Places still on sale, never below zero. */
        public long left() {
            return Math.max(0L, places - taken);
        }
    }

    /**
     * An event's bookings per ticket type, counted and added up by
     * booking-service, each with one page of its tickets, newest booking first
     * ({@code GET /bookings/by-event/{eventId}/ticket-types}). A ticket type
     * nobody ever booked is absent. Asked with the caller's own session, which
     * booking-service checks against the event. Empty Optional on any failure.
     */
    public Optional<List<TicketTypeBookings>> fetchTicketTypes(UUID eventId, int page, int size, String authHeader) {
        try {
            String body = restClient.get()
                    .uri(uri -> uri.path("/bookings/by-event/{eventId}/ticket-types")
                            .queryParam("page", page).queryParam("size", size).build(eventId))
                    .headers(headers -> {
                        if (authHeader != null && !authHeader.isBlank()) {
                            headers.set(HttpHeaders.AUTHORIZATION, authHeader);
                        }
                    })
                    .retrieve()
                    .body(String.class);
            if (body == null) {
                return Optional.empty();
            }
            return Optional.ofNullable(objectMapper.readValue(body,
                    new TypeReference<ApiResult<List<TicketTypeBookings>>>() { }).getData());
        } catch (Exception e) {
            log.warn("booking-service ticket types unavailable eventId={} cause={}", eventId, e.toString());
            return Optional.empty();
        }
    }

    /**
     * One ticket type's bookings. A ticket with no place, an infant on a lap,
     * is counted among the tickets and not among the places.
     *
     * @param lastBookedAt when its newest ticket was booked
     * @param revenue      per currency, the cell's first
     * @param items        one page of its tickets
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TicketTypeBookings(UUID categoryId, long tickets, long pendingTickets, long paidTickets,
                                     long cancelledTickets, long pendingPlaces, long paidPlaces,
                                     LocalDateTime lastBookedAt, List<Revenue> revenue,
                                     List<CategoryBookingDTO> items) {

        public TicketTypeBookings {
            revenue = revenue == null ? List.of() : revenue;
            items = items == null ? List.of() : items;
        }

        /** What its pending and its paid tickets cost in one currency. */
        @JsonIgnoreProperties(ignoreUnknown = true)
        public record Revenue(String currency, long pendingTickets, long paidTickets, BigDecimal pending,
                              BigDecimal paid) {
        }
    }
}
