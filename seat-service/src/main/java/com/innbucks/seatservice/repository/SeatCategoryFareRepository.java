package com.innbucks.seatservice.repository;

import com.innbucks.seatservice.entity.SeatCategoryFare;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SeatCategoryFareRepository extends JpaRepository<SeatCategoryFare, UUID> {

    List<SeatCategoryFare> findByCategoryIdOrderByPositionAsc(UUID categoryId);

    List<SeatCategoryFare> findByCategoryIdInOrderByCategoryIdAscPositionAsc(Collection<UUID> categoryIds);
}
