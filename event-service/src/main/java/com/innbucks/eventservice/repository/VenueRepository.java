package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.Venue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface VenueRepository extends JpaRepository<Venue, UUID> {

    /** An organizer's own venues and InnBucks' shared ones, not deleted. */
    @Query("SELECT v FROM Venue v WHERE v.deletedAt IS NULL"
            + " AND (v.ownerOrganizerUuid IS NULL OR v.ownerOrganizerUuid = :organizer) ORDER BY v.name, v.venueId")
    List<Venue> findVisibleTo(@Param("organizer") UUID organizer);
}
