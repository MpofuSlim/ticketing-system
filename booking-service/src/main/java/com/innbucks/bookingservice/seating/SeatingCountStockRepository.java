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

    /** A count block's new capacity; never below what is sold, held and kept off sale (0 rows when it would be). */
    @Modifying
    @Query(value = "UPDATE seating_count_stock SET capacity = :capacity "
            + "WHERE block_id = :blockId AND sold + held + blocked <= :capacity", nativeQuery = true)
    int resize(@Param("blockId") UUID blockId, @Param("capacity") int capacity);

    /** Removes a block's count stock; only while nothing on it is sold, held or kept off sale (0 rows otherwise). */
    @Modifying
    @Query(value = "DELETE FROM seating_count_stock WHERE block_id = :blockId AND sold = 0 AND held = 0 "
            + "AND blocked = 0",
            nativeQuery = true)
    int deleteUntaken(@Param("blockId") UUID blockId);

    /** Places sold, held or kept off sale on the event's count blocks. */
    @Query(value = "SELECT COALESCE(SUM(sold + held + blocked), 0) FROM seating_count_stock "
            + "WHERE event_id = :eventId",
            nativeQuery = true)
    long takenOnEvent(@Param("eventId") UUID eventId);

    /** Holds places on a count block for a booking being paid; 0 rows when they no longer fit (TIC-40). */
    @Modifying
    @Query(value = "UPDATE seating_count_stock SET held = held + :n "
            + "WHERE block_id = :blockId AND sold + held + blocked + :n <= capacity", nativeQuery = true)
    int hold(@Param("blockId") UUID blockId, @Param("n") int n);

    /** Sells places outright (a resurrect: already paid); 0 rows when they no longer fit. */
    @Modifying
    @Query(value = "UPDATE seating_count_stock SET sold = sold + :n "
            + "WHERE block_id = :blockId AND sold + held + blocked + :n <= capacity", nativeQuery = true)
    int sell(@Param("blockId") UUID blockId, @Param("n") int n);

    /** Held places become sold: the booking was paid. */
    @Modifying
    @Query(value = "UPDATE seating_count_stock SET held = held - :n, sold = sold + :n "
            + "WHERE block_id = :blockId AND held >= :n", nativeQuery = true)
    int sellHeld(@Param("blockId") UUID blockId, @Param("n") int n);

    /** Held places go back on sale. */
    @Modifying
    @Query(value = "UPDATE seating_count_stock SET held = held - :n WHERE block_id = :blockId AND held >= :n",
            nativeQuery = true)
    int releaseHeld(@Param("blockId") UUID blockId, @Param("n") int n);

    /** Sold places go back on sale. */
    @Modifying
    @Query(value = "UPDATE seating_count_stock SET sold = sold - :n WHERE block_id = :blockId AND sold >= :n",
            nativeQuery = true)
    int releaseSold(@Param("blockId") UUID blockId, @Param("n") int n);

    /**
     * Sets how many of a count block's places are kept off sale (TIC-7); 0 rows
     * when they don't fit beside what is sold and held.
     */
    @Modifying
    @Query(value = "UPDATE seating_count_stock SET blocked = :n, blocked_reason = :reason, blocked_by = :by, "
            + "blocked_at = :at WHERE block_id = :blockId AND sold + held + :n <= capacity", nativeQuery = true)
    int setBlocked(@Param("blockId") UUID blockId, @Param("n") int n, @Param("reason") String reason,
                   @Param("by") String by, @Param("at") java.time.LocalDateTime at);
}
