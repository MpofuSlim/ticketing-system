package com.innbucks.bookingservice.seating;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface SeatingPlanBlockRepository extends JpaRepository<SeatingPlanBlock, UUID> {

    List<SeatingPlanBlock> findByPlanIdOrderByPosition(UUID planId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SeatingPlanBlock b where b.planId = :planId")
    int deleteByPlanId(@Param("planId") UUID planId);
}
