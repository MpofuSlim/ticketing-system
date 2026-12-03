package com.innbucks.bookingservice.seating;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SeatingClaimRepository extends JpaRepository<SeatingClaim, UUID> {

    long countByEventId(UUID eventId);

    /** Every place taken on the event, by block: what a plan change must keep. */
    @Query("select new com.innbucks.bookingservice.seating.TakenPlace(c.blockId, c.placeKey) "
            + "from SeatingClaim c where c.eventId = :eventId")
    List<TakenPlace> takenPlaces(@Param("eventId") UUID eventId);

    /** Every place taken in these blocks, whatever its status (TIC-40: what a sale must leave alone). */
    @Query("select c.placeKey from SeatingClaim c where c.blockId in :blockIds")
    List<String> placeKeysInBlocks(@Param("blockIds") Collection<UUID> blockIds);

    /** Which of these places of the event are taken: a resurrect takes back only free ones. */
    @Query("select c.placeKey from SeatingClaim c where c.eventId = :eventId and c.placeKey in :placeKeys")
    List<String> takenAmong(@Param("eventId") UUID eventId, @Param("placeKeys") Collection<String> placeKeys);

    /** A booking's held seats become sold (TIC-40): its payment landed. */
    @Modifying
    @Query(value = "UPDATE seating_claims SET status = 'SOLD', held_until = NULL, updated_at = :now "
            + "WHERE booking_id = :bookingId AND status = 'HELD'", nativeQuery = true)
    int sellHeld(@Param("bookingId") UUID bookingId, @Param("now") LocalDateTime now);

    /** A booking's seats go back on sale (TIC-40): it was cancelled, expired, reversed or voided. */
    @Modifying
    @Query(value = "DELETE FROM seating_claims WHERE booking_id = :bookingId", nativeQuery = true)
    int releaseBooking(@Param("bookingId") UUID bookingId);

    /** Every place taken on the event, with its block and state (TIC-41: the public availability). */
    @Query("select new com.innbucks.bookingservice.seating.ClaimState("
            + "c.blockId, c.placeKey, c.status) from SeatingClaim c where c.eventId = :eventId")
    List<ClaimState> statesOnEvent(@Param("eventId") UUID eventId);

    /** These places' claims on the event (TIC-7: what a hold or a release finds). */
    List<SeatingClaim> findByEventIdAndPlaceKeyIn(UUID eventId, Collection<String> placeKeys);

    /** The seats kept off sale on the event (TIC-7), by place. */
    List<SeatingClaim> findByEventIdAndStatusOrderByPlaceKey(UUID eventId, SeatingClaim.Status status);
}
