package com.innbucks.eventservice.dto.lifecycle;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One cancelled event, on {@code GET /events/internal/cancellations} (TIC-58):
 * what booking-service needs to cancel its bookings and tell the buyers.
 * S2S only, so every time is UTC.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "CancelledEvent")
public class CancelledEventDTO {
    private UUID eventId;
    private UUID organizerUuid;
    private String title;
    private LocalDateTime startDateTime;
    private LocalDateTime cancelledAt;
    private String reason;
}
