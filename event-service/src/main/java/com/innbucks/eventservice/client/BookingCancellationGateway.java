package com.innbucks.eventservice.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Tells booking-service that an event was cancelled (TIC-58), so it cancels
 * the event's bookings and records what each buyer is owed
 * ({@code POST /bookings/internal/events/{eventId}/cancellation}). Called after
 * the cancel has committed, with no transaction open.
 *
 * <p>This call is a head start, not the only way booking-service learns: it
 * also reads {@code GET /events/internal/cancellations} every minute, so a
 * call that fails here is caught up by itself. That is why a failure is
 * logged and answered empty, never thrown: the event is cancelled either way.
 */
@Component
@Slf4j
public class BookingCancellationGateway {

    private final RestTemplate restTemplate;
    private final String bookingServiceBaseUrl;
    private final String internalToken;

    public BookingCancellationGateway(
            RestTemplate restTemplate,
            @Value("${booking-service.base-url:http://booking-service}") String bookingServiceBaseUrl,
            @Value("${innbucks.internal-api-token:}") String internalToken) {
        this.restTemplate = restTemplate;
        this.bookingServiceBaseUrl = bookingServiceBaseUrl;
        this.internalToken = internalToken;
    }

    /** What booking-service did with the bookings so far. */
    public record Progress(long bookingsCancelled, long refundsOwed, boolean complete) {}

    /**
     * Hands the cancellation over; empty when booking-service could not be
     * asked or answered something unreadable (it catches up on its own).
     */
    public Optional<Progress> cancelBookings(UUID eventId, UUID organizerUuid, String title,
                                             LocalDateTime startUtc, LocalDateTime cancelledAtUtc,
                                             String reason) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("X-Internal-Token", internalToken);
            Map<String, Object> body = new HashMap<>();
            body.put("organizerUuid", organizerUuid);
            body.put("title", title);
            // Explicit UTC instants as text: the outbound body never depends on
            // which Jackson renders it, and booking-service reads "Z" as UTC.
            body.put("startDateTime", utc(startUtc));
            body.put("cancelledAt", utc(cancelledAtUtc));
            body.put("reason", reason);
            String url = bookingServiceBaseUrl + "/bookings/internal/events/" + eventId + "/cancellation";
            ResponseEntity<Map> response = restTemplate.postForEntity(url, new HttpEntity<>(body, headers), Map.class);
            Map<?, ?> raw = response.getBody();
            Object data = raw == null ? null : raw.get("data");
            if (!(data instanceof Map<?, ?> progress)) {
                log.warn("Booking cancellation answered without progress eventId={}", eventId);
                return Optional.empty();
            }
            return Optional.of(new Progress(number(progress.get("bookingsCancelled")),
                    number(progress.get("refundsOwed")), Boolean.TRUE.equals(progress.get("complete"))));
        } catch (RuntimeException ex) {
            log.warn("Booking cancellation not handed over eventId={}; booking-service will catch up. cause={}",
                    eventId, ex.toString());
            return Optional.empty();
        }
    }

    private static String utc(LocalDateTime value) {
        return value == null ? null
                : value.atOffset(java.time.ZoneOffset.UTC).format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }
}
