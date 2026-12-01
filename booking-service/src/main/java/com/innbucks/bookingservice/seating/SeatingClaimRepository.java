package com.innbucks.bookingservice.seating;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface SeatingClaimRepository extends JpaRepository<SeatingClaim, UUID> {

    long countByEventId(UUID eventId);
}
