package com.innbucks.bookingservice.seating;

import java.util.UUID;

/** One taken place on an event: its block, its key and whether it is held, sold or kept off sale (TIC-41). */
public record ClaimState(UUID blockId, String placeKey, SeatingClaim.Status status) {
}
