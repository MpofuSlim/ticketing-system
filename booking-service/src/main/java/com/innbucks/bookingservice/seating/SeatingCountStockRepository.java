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

    /** A count block's new capacity; never below what is sold and held (0 rows when it would be). */
    @Modifying
    @Query(value = "UPDATE seating_count_stock SET capacity = :capacity "
            + "WHERE block_id = :blockId AND sold + held <= :capacity", nativeQuery = true)
    int resize(@Param("blockId") UUID blockId, @Param("capacity") int capacity);

    /** Removes a block's count stock; only while nothing on it is sold or held (0 rows otherwise). */
    @Modifying
    @Query(value = "DELETE FROM seating_count_stock WHERE block_id = :blockId AND sold = 0 AND held = 0",
            nativeQuery = true)
    int deleteUntaken(@Param("blockId") UUID blockId);

    /** Places sold or held on the event's count blocks. */
    @Query(value = "SELECT COALESCE(SUM(sold + held), 0) FROM seating_count_stock WHERE event_id = :eventId",
            nativeQuery = true)
    long takenOnEvent(@Param("eventId") UUID eventId);
}
