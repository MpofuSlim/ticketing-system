package com.innbucks.bookingservice.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One cancelled event (event-service V26, TIC-58), as handed over on
 * {@code POST /bookings/internal/events/{eventId}/cancellation} or read from
 * {@code GET /events/internal/cancellations}. Times are UTC.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CancelledEventDTO {
    private UUID eventId;
    private UUID organizerUuid;
    private String title;
    private LocalDateTime startDateTime;
    private LocalDateTime cancelledAt;
    private String reason;
}
