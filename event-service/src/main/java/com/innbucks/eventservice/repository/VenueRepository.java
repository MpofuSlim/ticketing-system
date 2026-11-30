package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.Venue;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

    /**
     * {@link #findVisibleTo} paged, with a name or city search ({@code pattern}
     * is a lower-case LIKE pattern, {@code "%"} for everything).
     */
    @Query(value = "SELECT v FROM Venue v WHERE v.deletedAt IS NULL"
            + " AND (v.ownerOrganizerUuid IS NULL OR v.ownerOrganizerUuid = :organizer)"
            + " AND (LOWER(v.name) LIKE :pattern OR LOWER(COALESCE(v.city, '')) LIKE :pattern)"
            + " ORDER BY v.name, v.venueId",
            countQuery = "SELECT COUNT(v) FROM Venue v WHERE v.deletedAt IS NULL"
                    + " AND (v.ownerOrganizerUuid IS NULL OR v.ownerOrganizerUuid = :organizer)"
                    + " AND (LOWER(v.name) LIKE :pattern OR LOWER(COALESCE(v.city, '')) LIKE :pattern)")
    Page<Venue> searchVisibleTo(@Param("organizer") UUID organizer, @Param("pattern") String pattern,
                                Pageable pageable);

    /** Every venue not deleted, for InnBucks staff, with the same search. */
    @Query(value = "SELECT v FROM Venue v WHERE v.deletedAt IS NULL"
            + " AND (LOWER(v.name) LIKE :pattern OR LOWER(COALESCE(v.city, '')) LIKE :pattern)"
            + " ORDER BY v.name, v.venueId",
            countQuery = "SELECT COUNT(v) FROM Venue v WHERE v.deletedAt IS NULL"
                    + " AND (LOWER(v.name) LIKE :pattern OR LOWER(COALESCE(v.city, '')) LIKE :pattern)")
    Page<Venue> searchAll(@Param("pattern") String pattern, Pageable pageable);
}
