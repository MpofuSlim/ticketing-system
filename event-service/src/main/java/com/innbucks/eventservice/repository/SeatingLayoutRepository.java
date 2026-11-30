package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.SeatingLayout;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SeatingLayoutRepository extends JpaRepository<SeatingLayout, UUID>,
        JpaSpecificationExecutor<SeatingLayout> {

    /** A venue's layouts, not deleted. */
    List<SeatingLayout> findByVenueIdAndDeletedAtIsNullOrderByNameAscLayoutIdAsc(UUID venueId);

    /** How many layouts, not deleted, a venue still has: a venue with any is not deleted. */
    long countByVenueIdAndDeletedAtIsNull(UUID venueId);

    /**
     * The layout row, locked. Every change to a layout's versions takes it
     * first, so two "start a new draft" calls queue rather than both pass the
     * one-open-version check.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM SeatingLayout l WHERE l.layoutId = :id")
    Optional<SeatingLayout> lockById(@Param("id") UUID id);
}
