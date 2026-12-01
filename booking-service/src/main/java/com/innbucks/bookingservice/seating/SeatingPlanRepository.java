package com.innbucks.bookingservice.seating;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SeatingPlanRepository extends JpaRepository<SeatingPlan, UUID> {

    /**
     * The per-event seating lock's key (TIC-36): booking creation takes it
     * SHARED, a plan save or copy EXCLUSIVE, so a booking and a first plan can
     * never both pass their checks at once. Character-identical in both
     * statements below.
     */
    String LOCK_KEY = "hashtextextended('seating-plan:' || CAST(:eventId AS text), 0)";

    Optional<SeatingPlan> findByEventId(UUID eventId);

    List<SeatingPlan> findByEventIdIn(Collection<UUID> eventIds);

    boolean existsByEventId(UUID eventId);

    /** The event's plan, locked for a change. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from SeatingPlan p where p.eventId = :eventId")
    Optional<SeatingPlan> lockByEventId(@Param("eventId") UUID eventId);

    /** Waits for every booking being made on the event, and holds new ones back, until the transaction ends. */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(" + LOCK_KEY + ")) l", nativeQuery = true)
    Integer lockEventExclusive(@Param("eventId") UUID eventId);

    /** Taken by every booking: waits only for a plan being saved on the event. */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock_shared(" + LOCK_KEY + ")) l", nativeQuery = true)
    Integer lockEventShared(@Param("eventId") UUID eventId);

    /**
     * One ticket type's seating lock (TIC-40), two-integer form so it never
     * meets the one-key seating lock above. Every sale, confirm, release and
     * resurrect on a plan takes it for each ticket type it touches, in
     * ascending key order, after the event's seating lock: so a ticket type's
     * seats are picked by one booking at a time, and its price tiers, add-ons
     * and promo codes are counted exactly, as {@code category_inventory}'s row
     * lock does for an event with no plan.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(:namespace, :key)) l", nativeQuery = true)
    Integer lockTicketType(@Param("namespace") int namespace, @Param("key") int key);
}
