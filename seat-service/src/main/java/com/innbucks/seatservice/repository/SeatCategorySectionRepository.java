package com.innbucks.seatservice.repository;

import com.innbucks.seatservice.entity.SeatCategorySection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SeatCategorySectionRepository extends JpaRepository<SeatCategorySection, UUID> {

    List<SeatCategorySection> findByCategoryIdInOrderByCategoryIdAscPositionAsc(Collection<UUID> categoryIds);

    /** How many sections an event's live ticket types have in all. */
    @Query("SELECT COUNT(s) FROM SeatCategorySection s WHERE s.categoryId IN "
            + "(SELECT c.id FROM SeatCategory c WHERE c.eventId = :eventId AND c.deleted = false)")
    long countOnEvent(@Param("eventId") UUID eventId);
}
