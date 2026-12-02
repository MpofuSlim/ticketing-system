package com.innbucks.bookingservice.seating;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A seating plan as an organizer asks for it (TIC-6, TIC-36): the approved
 * layout version it sells on, its blocks, in order, and optionally a colour per
 * ticket type ({@code categoryColours}, TIC-133; null = keep the plan's
 * colours, empty = none). Checked against the map by
 * {@link SeatingPlanValidator}; nothing here is trusted until then.
 */
public record PlanRequest(UUID layoutVersionId, List<Block> blocks, Map<UUID, String> categoryColours) {

    public PlanRequest(UUID layoutVersionId, List<Block> blocks) {
        this(layoutVersionId, blocks, null);
    }

    /**
     * One block.
     *
     * <ul>
     *   <li>{@code id}: a block the plan already has, kept (its sales stay with
     *       it); left out for a new block.</li>
     *   <li>{@code categoryId}: the seat-service category (ticket type) it sells.</li>
     *   <li>{@code kind} and the list it uses: {@code rows} for ROWS (row labels),
     *       {@code seats} for SEATS (seat keys), {@code units} for UNITS (unit
     *       codes), none for SECTION.</li>
     *   <li>A vehicle's deck (TIC-74) takes SECTION (the whole deck) or SEATS
     *       ({@code L:12}).</li>
     *   <li>{@code sellMode}: left out, a standing section sells BY_COUNT and every
     *       other section BY_SEAT. A seated block may sell BY_COUNT (unreserved
     *       seating: its seats, none named).</li>
     *   <li>{@code capacity}: for a block on a standing section only; left out, the
     *       block sells the whole section.</li>
     * </ul>
     */
    public record Block(UUID id, UUID categoryId, PlanBlockKind kind, String sectionCode,
                        List<String> rows, List<String> seats, List<String> units, Integer capacity,
                        SellMode sellMode) {

        /** A new block, sold the way its section sells. */
        public Block(UUID categoryId, PlanBlockKind kind, String sectionCode,
                     List<String> rows, List<String> seats, List<String> units, Integer capacity) {
            this(null, categoryId, kind, sectionCode, rows, seats, units, capacity, null);
        }
    }
}
