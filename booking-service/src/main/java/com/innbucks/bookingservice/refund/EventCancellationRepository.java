package com.innbucks.bookingservice.refund;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EventCancellationRepository extends JpaRepository<EventCancellation, UUID> {

    /**
     * Records a cancellation once; a second hand-over of the same event (a
     * retry, or the job reading it again) changes nothing.
     */
    @Modifying
    @Query(value = """
        INSERT INTO event_cancellations
            (event_id, organizer_uuid, title, start_date_time, cancelled_at, reason, received_at,
             bookings_cancelled, refunds_owed)
        VALUES (:eventId, :organizerUuid, :title, :start, :cancelledAt, :reason, :receivedAt, 0, 0)
        ON CONFLICT (event_id) DO NOTHING
    """, nativeQuery = true)
    int insertIfAbsent(@Param("eventId") UUID eventId,
                       @Param("organizerUuid") UUID organizerUuid,
                       @Param("title") String title,
                       @Param("start") LocalDateTime start,
                       @Param("cancelledAt") LocalDateTime cancelledAt,
                       @Param("reason") String reason,
                       @Param("receivedAt") LocalDateTime receivedAt);

    /** Still being worked through, or cancelled recently enough to look again. */
    @Query("""
        SELECT c FROM EventCancellation c
        WHERE c.completedAt IS NULL OR c.cancelledAt >= :since
        ORDER BY c.cancelledAt ASC
    """)
    List<EventCancellation> findToSweep(@Param("since") LocalDateTime since);

    Optional<EventCancellation> findTopByOrderByCancelledAtDesc();

    @Modifying
    @Query("""
        UPDATE EventCancellation c
        SET c.bookingsCancelled = c.bookingsCancelled + :cancelled,
            c.refundsOwed = c.refundsOwed + :refunds
        WHERE c.eventId = :eventId
    """)
    int addProgress(@Param("eventId") UUID eventId,
                    @Param("cancelled") long cancelled,
                    @Param("refunds") long refunds);

    @Modifying
    @Query("UPDATE EventCancellation c SET c.completedAt = :now WHERE c.eventId = :eventId AND c.completedAt IS NULL")
    int markCompleted(@Param("eventId") UUID eventId, @Param("now") LocalDateTime now);
}
