package com.innbucks.eventservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** An event's on-sale queue (TIC-52), present only on an event that has one. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "EventQueue", description = "The event's on-sale queue (TIC-52). Buyers join it at POST "
        + "/bookings/queue/{eventId} and book with the admission pass it gives them.")
public class QueueDTO {

    @Schema(example = "2026-12-10T09:00:00+02:00", nullable = true,
            description = "When the queue opens: the event's ticket sales start. Everyone who joins before it is "
                    + "put in a random order at the open; after it, first come, first served. Null: open now.")
    private LocalDateTime opensAt;

    @Schema(example = "300", description = "How many people the queue lets through a minute.")
    private Integer admitPerMinute;
}
