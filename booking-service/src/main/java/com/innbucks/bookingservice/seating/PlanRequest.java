package com.innbucks.bookingservice.seating;

import java.util.List;
import java.util.UUID;

/**
 * A seating plan as an organizer asks for it (TIC-6): the approved layout
 * version it sells on and its blocks, in order. Checked against the map by
 * {@link SeatingPlanValidator}; nothing here is trusted until then.
 */
public record PlanRequest(UUID layoutVersionId, List<Block> blocks) {

    /**
     * One block. {@code categoryId} is the seat-service category (ticket type)
     * it sells. Which list is used depends on {@code kind}: {@code rows} for
     * ROWS (row labels), {@code seats} for SEATS (seat keys), {@code units} for
     * UNITS (unit codes), none for SECTION. {@code capacity} is for a block on
     * a standing section only; left out, the block sells the whole section.
     */
    public record Block(UUID categoryId, PlanBlockKind kind, String sectionCode,
                        List<String> rows, List<String> seats, List<String> units, Integer capacity) { }
}
