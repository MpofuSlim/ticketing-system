package com.innbucks.eventservice.client;

import lombok.extern.slf4j.Slf4j;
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

    private final RestTemplate restTemplate;
    private final CircuitBreaker circuitBreaker;
    private final String baseUrl;
    private final String internalToken;

    public SeatingPlanGateway(RestTemplate restTemplate,
                              CircuitBreakerFactory<?, ?> circuitBreakerFactory,
                              @Value("${booking-service.base-url:http://booking-service}") String baseUrl,
                              @Value("${innbucks.internal-api-token}") String internalToken) {
        this.restTemplate = restTemplate;
        this.circuitBreaker = circuitBreakerFactory.create("bookingSeatingPlans");
        this.baseUrl = baseUrl;
        this.internalToken = internalToken;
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
