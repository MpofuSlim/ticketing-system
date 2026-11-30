package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.SeatingLayout;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SeatingLayoutRepository extends JpaRepository<SeatingLayout, UUID> {

    /** A venue's layouts, not deleted. */
    List<SeatingLayout> findByVenueIdAndDeletedAtIsNullOrderByNameAscLayoutIdAsc(UUID venueId);
}
