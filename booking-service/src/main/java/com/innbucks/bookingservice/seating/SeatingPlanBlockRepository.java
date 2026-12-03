package com.innbucks.bookingservice.seating;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SeatingPlanBlockRepository extends JpaRepository<SeatingPlanBlock, UUID> {

    List<SeatingPlanBlock> findByPlanIdOrderByPosition(UUID planId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SeatingPlanBlock b where b.planId = :planId")
    int deleteByPlanId(@Param("planId") UUID planId);

    /** Places each ticket type's blocks sell, across every plan (TIC-38). */
    @Query("select new com.innbucks.bookingservice.seating.CategoryCount(b.categoryId, sum(b.placeCount)) "
            + "from SeatingPlanBlock b where b.categoryId in :ids group by b.categoryId")
    List<CategoryCount> placesByCategory(@Param("ids") Collection<UUID> ids);

    /** Seats and units held, sold or kept off sale, per ticket type. A claim row exists only once taken. */
    @Query("select new com.innbucks.bookingservice.seating.CategoryCount(b.categoryId, count(c)) "
            + "from SeatingClaim c, SeatingPlanBlock b where b.id = c.blockId and b.categoryId in :ids "
            + "group by b.categoryId")
    List<CategoryCount> claimsByCategory(@Param("ids") Collection<UUID> ids);

    /** Places sold, held or kept off sale on count blocks (standing, unreserved), per ticket type. */
    @Query("select new com.innbucks.bookingservice.seating.CategoryCount(b.categoryId, "
            + "sum(s.sold + s.held + s.blocked)) "
            + "from SeatingCountStock s, SeatingPlanBlock b where b.id = s.blockId and b.categoryId in :ids "
            + "group by b.categoryId")
    List<CategoryCount> countStockByCategory(@Param("ids") Collection<UUID> ids);
}
