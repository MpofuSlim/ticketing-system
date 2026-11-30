package com.innbucks.bookingservice.refund;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A cancelled event whose bookings this service cancels (V37, TIC-58). The
 * event's own record is event-service's; this is what the cancellation job
 * needs, copied when the cancellation is handed over or read by the job.
 */
@Entity
@Table(name = "event_cancellations")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventCancellation {

    @Id
    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "organizer_uuid")
    private UUID organizerUuid;

    @Column(length = 255)
    private String title;

    @Column(name = "start_date_time")
    private LocalDateTime startDateTime;

    @Column(name = "cancelled_at", nullable = false)
    private LocalDateTime cancelledAt;

    @Column(length = 1000)
    private String reason;

    @Column(name = "received_at", nullable = false)
    private LocalDateTime receivedAt;

    /** When the last active booking was cancelled; the job still looks again for two days. */
    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "bookings_cancelled", nullable = false)
    private long bookingsCancelled;

    @Column(name = "refunds_owed", nullable = false)
    private long refundsOwed;
}
