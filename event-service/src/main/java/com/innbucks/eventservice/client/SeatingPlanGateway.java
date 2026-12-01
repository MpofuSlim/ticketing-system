package com.innbucks.eventservice.client;

import com.innbucks.eventservice.cache.ReadCacheConfig;
import com.innbucks.eventservice.cache.ReadThroughCache;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.CacheManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * booking-service's seating plans (TIC-36), asked by event-service: how many
 * places an event's plan sells (before lowering its capacity), and copying a
 * series template's plan onto a new date (the generator). Both internal:
 * X-Internal-Token on {@code /bookings/internal/seating-plans/**}.
 */
@Component
@Slf4j
public class SeatingPlanGateway {

    /** What a copy did. */
    public enum Copy {
        /** The date has the template's plan now, or already had a plan, or the template has none. */
        DONE,
        /** booking-service answered no (the date lacks a ticket type, or a 4xx): the next run asks again. */
        REFUSED,
        /** No answer: the next run asks again. */
        UNAVAILABLE
    }

    /** How many event ids one published-maps call names: they ride the query string. */
    static final int PUBLISHED_BATCH = 100;

    /** What the cache holds for an event booking-service says has no published plan. */
    private static final String NO_MAP = "none";

    private final RestTemplate restTemplate;
    private final CircuitBreaker circuitBreaker;
    private final String baseUrl;
    private final String internalToken;
    private final ReadThroughCache mapCache;

    @org.springframework.beans.factory.annotation.Autowired
    public SeatingPlanGateway(RestTemplate restTemplate,
                              CircuitBreakerFactory<?, ?> circuitBreakerFactory,
                              @Value("${booking-service.base-url:http://booking-service}") String baseUrl,
                              @Value("${innbucks.internal-api-token}") String internalToken,
                              @org.springframework.beans.factory.annotation.Qualifier(ReadCacheConfig.READ_CACHE_MANAGER)
                              CacheManager cacheManager) {
        this.restTemplate = restTemplate;
        this.circuitBreaker = circuitBreakerFactory.create("bookingSeatingPlans");
        this.baseUrl = baseUrl;
        this.internalToken = internalToken;
        this.mapCache = ReadThroughCache.of(cacheManager, ReadCacheConfig.SEATING_MAPS);
    }

    /** No cache: every {@link #publishedMaps} call asks booking-service. */
    public SeatingPlanGateway(RestTemplate restTemplate, CircuitBreakerFactory<?, ?> circuitBreakerFactory,
                              String baseUrl, String internalToken) {
        this(restTemplate, circuitBreakerFactory, baseUrl, internalToken, null);
    }

    /**
     * The approved map each event sells on, for the events whose seating plan
     * is PUBLISHED (TIC-45): what {@code seatingMap} on an event response says.
     * Display only, best-effort: an event booking-service could not be asked
     * about is simply absent, and the page still serves. Never read this to
     * decide anything: a booking asks booking-service itself.
     *
     * <p>Cached per event ({@code events.cache.published-seating-maps}, 30s), "no plan"
     * included; a failure is never cached. One call per
     * {@value #PUBLISHED_BATCH} events not in this pod's cache.
     */
    @SuppressWarnings("unchecked")
    public Map<UUID, UUID> publishedMaps(java.util.Collection<UUID> eventIds) {
        Map<UUID, UUID> out = new LinkedHashMap<>();
        if (eventIds == null || eventIds.isEmpty()) {
            return out;
        }
        java.util.List<UUID> missing = new java.util.ArrayList<>();
        for (UUID id : new java.util.LinkedHashSet<>(eventIds)) {
            if (id == null) {
                continue;
            }
            org.springframework.cache.Cache.ValueWrapper hit = mapCache.lookup(id);
            if (hit == null) {
                missing.add(id);
            } else if (hit.get() instanceof UUID version) {
                out.put(id, version);
            }
        }
        for (int from = 0; from < missing.size(); from += PUBLISHED_BATCH) {
            java.util.List<UUID> batch = missing.subList(from, Math.min(missing.size(), from + PUBLISHED_BATCH));
            Map<UUID, UUID> answer = circuitBreaker.run(() -> fetchPublished(batch), failure -> {
                log.warn("Published seating maps unavailable events={} cause={}", batch.size(), causeOf(failure));
                return null;
            });
            if (answer == null) {
                continue;
            }
            for (UUID id : batch) {
                UUID version = answer.get(id);
                mapCache.put(id, version == null ? NO_MAP : version);
                if (version != null) {
                    out.put(id, version);
                }
            }
        }
        return out;
    }

    /** booking-service's answer, or null when it sent no readable list (never cached). */
    @SuppressWarnings("unchecked")
    private Map<UUID, UUID> fetchPublished(java.util.List<UUID> eventIds) {
        org.springframework.web.util.UriComponentsBuilder uri = org.springframework.web.util.UriComponentsBuilder
                .fromUriString(baseUrl).path("/bookings/internal/seating-plans/published");
        for (UUID id : eventIds) {
            uri.queryParam("eventIds", id.toString());
        }
        ResponseEntity<Map> response = restTemplate.exchange(uri.toUriString(), HttpMethod.GET,
                new HttpEntity<>(headers()), Map.class);
        Object data = response.getBody() == null ? null : response.getBody().get("data");
        if (!(data instanceof java.util.List<?> rows)) {
            return null;
        }
        Map<UUID, UUID> answer = new LinkedHashMap<>();
        for (Object row : rows) {
            if (row instanceof Map<?, ?> m && m.get("eventId") != null && m.get("layoutVersionId") != null) {
                try {
                    answer.put(UUID.fromString(m.get("eventId").toString()),
                            UUID.fromString(m.get("layoutVersionId").toString()));
                } catch (IllegalArgumentException ignored) {
                    // A malformed id is skipped: the event shows no seat map.
                }
            }
        }
        return answer;
    }

    /**
     * How many places the event's plan sells: {@code Optional.of(0)} when it
     * has no plan, EMPTY when booking-service could not be asked. A capacity
     * check refuses on empty: never read an outage as "no plan".
     */
    @SuppressWarnings("unchecked")
    public Optional<Integer> placesIfKnown(UUID eventId) {
        return circuitBreaker.run(() -> {
            ResponseEntity<Map> response = restTemplate.exchange(
                    baseUrl + "/bookings/internal/seating-plans/" + eventId + "/places", HttpMethod.GET,
                    new HttpEntity<>(headers()), Map.class);
            Object data = response.getBody() == null ? null : response.getBody().get("data");
            if (!(data instanceof Map<?, ?> answer) || !(answer.get("hasPlan") instanceof Boolean hasPlan)) {
                return Optional.<Integer>empty();
            }
            if (!hasPlan) {
                return Optional.of(0);
            }
            return answer.get("places") instanceof Number places
                    ? Optional.of(places.intValue()) : Optional.<Integer>empty();
        }, failure -> {
            log.warn("Seating plan places unavailable eventId={} cause={}", eventId, causeOf(failure));
            return Optional.empty();
        });
    }

    /** Copies the template's plan onto a new series date; {@code categoryIds} maps template ticket types to the date's. */
    @SuppressWarnings("unchecked")
    public Copy copy(UUID templateId, UUID dateId, Map<UUID, UUID> categoryIds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("templateEventId", templateId);
        body.put("dateEventId", dateId);
        body.put("categoryIds", categoryIds == null ? Map.of() : categoryIds);
        HttpHeaders headers = headers();
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            return circuitBreaker.run(() -> {
                ResponseEntity<Map> response = restTemplate.exchange(baseUrl + "/bookings/internal/seating-plans/copy",
                        HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
                Object data = response.getBody() == null ? null : response.getBody().get("data");
                Object outcome = data instanceof Map<?, ?> answer ? answer.get("outcome") : null;
                if (outcome == null) {
                    return Copy.UNAVAILABLE;
                }
                return "TICKET_TYPES_DIFFER".equals(outcome) ? Copy.REFUSED : Copy.DONE;
            }, failure -> {
                if (failure instanceof HttpClientErrorException refused) {
                    log.warn("Seating plan copy refused templateId={} dateId={} status={}", templateId, dateId,
                            refused.getStatusCode().value());
                    return Copy.REFUSED;
                }
                log.warn("Seating plan copy unavailable templateId={} dateId={} cause={}", templateId, dateId,
                        causeOf(failure));
                return Copy.UNAVAILABLE;
            });
        } catch (RuntimeException e) {
            log.warn("Seating plan copy failed templateId={} dateId={} cause={}", templateId, dateId,
                    e.getClass().getSimpleName());
            return Copy.UNAVAILABLE;
        }
    }

    private static String causeOf(Throwable failure) {
        return failure == null ? "unknown" : failure.getClass().getSimpleName();
    }

    private HttpHeaders headers() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Internal-Token", internalToken);
        return headers;
    }
}
