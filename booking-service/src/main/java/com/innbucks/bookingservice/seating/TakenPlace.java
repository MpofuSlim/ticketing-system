package com.innbucks.bookingservice.seating;

import java.util.UUID;

/** A place taken on an event (a claim): which block holds it, and the place's key. */
public record TakenPlace(UUID blockId, String placeKey) { }
