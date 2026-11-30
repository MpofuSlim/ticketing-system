package com.innbucks.eventservice.dto.lifecycle;

import com.innbucks.eventservice.dto.EventResponseDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** The answer to {@code POST /events/{id}/cancel}: the event, and how far its bookings got. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "EventCancellation")
public class EventCancellationDTO {

    @Schema(description = "The event as it now is (salesStatus CANCELLED).")
    private EventResponseDTO event;

    @Schema(description = "What happened to the bookings so far.")
    private Bookings bookings;

    /** The bookings' side of a cancellation. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(name = "EventCancellationBookings")
    public static class Bookings {

        @Schema(example = "DONE", description = "DONE: every booking is cancelled and every refund owed is "
                + "recorded. IN_PROGRESS: a large event is still being worked through; it finishes on its own "
                + "within minutes. PENDING: the booking side could not be reached just now; it catches up on its "
                + "own within minutes. Nothing for the organizer to do in any case.")
        private String status;

        @Schema(example = "212", description = "Bookings cancelled so far; absent when PENDING.")
        private Long cancelled;

        @Schema(example = "180", description = "Refunds owed recorded so far; absent when PENDING.")
        private Long refundsOwed;
    }
}
