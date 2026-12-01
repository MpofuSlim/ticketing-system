package com.innbucks.bookingservice.seating;

import java.util.UUID;

/** One grouped figure per ticket type, read by {@link SeatingPlanBlockRepository}. */
public record CategoryCount(UUID categoryId, Long count) {

    public long value() {
        return count == null ? 0L : count;
    }
}
