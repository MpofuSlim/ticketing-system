package com.innbucks.bookingservice.seating;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface SeatingPlanRepository extends JpaRepository<SeatingPlan, UUID> {

    Optional<SeatingPlan> findByEventId(UUID eventId);

    /** The event's plan, locked for a change. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from SeatingPlan p where p.eventId = :eventId")
    Optional<SeatingPlan> lockByEventId(@Param("eventId") UUID eventId);
}
