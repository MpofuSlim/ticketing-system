package com.innbucks.bookingservice.seating;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A seating plan that fits its map (TIC-6), as {@link SeatingPlanValidator}
 * hands it back: every code spelled as the map spells it, and each block's
 * places counted.
 */
public record CheckedPlan(UUID layoutVersionId, List<Block> blocks) {

    /**
     * One checked block. {@code places} are the map's row labels (ROWS), seat
     * keys (SEATS) or unit codes (UNITS), and null for SECTION. {@code capacity}
     * is set for a count block only. {@code placeCount} is how many places it
     * sells: its seats, its units, or its count.
     */
    public record Block(int position, UUID categoryId, PlanBlockKind kind, String sectionCode,
                        List<String> places, Integer capacity, int placeCount, boolean countBlock) { }

    /** How many places each ticket type gets, in plan order. */
    public Map<UUID, Integer> placesByCategory() {
        Map<UUID, Integer> byCategory = new LinkedHashMap<>();
        for (Block block : blocks) {
            byCategory.merge(block.categoryId(), block.placeCount(), Integer::sum);
        }
        return byCategory;
    }
}
