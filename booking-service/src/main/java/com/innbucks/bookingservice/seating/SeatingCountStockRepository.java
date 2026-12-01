package com.innbucks.bookingservice.seating;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface SeatingCountStockRepository extends JpaRepository<SeatingCountStock, UUID> {

    List<SeatingCountStock> findByEventId(UUID eventId);

    /** Opens a count block's stock: nothing sold or held. */
    @Modifying
    @Query(value = "INSERT INTO seating_count_stock (block_id, event_id, capacity, sold, held) "
            + "VALUES (:blockId, :eventId, :capacity, 0, 0)", nativeQuery = true)
    int open(@Param("blockId") UUID blockId, @Param("eventId") UUID eventId, @Param("capacity") int capacity);

    /** Places sold or held on the event's count blocks. */
    @Query(value = "SELECT COALESCE(SUM(sold + held), 0) FROM seating_count_stock WHERE event_id = :eventId",
            nativeQuery = true)
    long takenOnEvent(@Param("eventId") UUID eventId);

    /** Removes the event's count stock; only ever called once nothing is taken. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "DELETE FROM seating_count_stock WHERE event_id = :eventId AND sold = 0 AND held = 0",
            nativeQuery = true)
    int deleteUntakenForEvent(@Param("eventId") UUID eventId);
}
