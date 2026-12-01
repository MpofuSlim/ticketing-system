package com.innbucks.bookingservice.seating;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface SeatingClaimRepository extends JpaRepository<SeatingClaim, UUID> {

    long countByEventId(UUID eventId);

    /** Every place taken on the event, by block: what a plan change must keep. */
    @Query("select new com.innbucks.bookingservice.seating.TakenPlace(c.blockId, c.placeKey) "
            + "from SeatingClaim c where c.eventId = :eventId")
    List<TakenPlace> takenPlaces(@Param("eventId") UUID eventId);
}
