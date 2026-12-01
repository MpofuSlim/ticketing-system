package com.innbucks.bookingservice.seating;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A seating plan that fits its map (TIC-6, TIC-36), as
 * {@link SeatingPlanValidator} hands it back: every code spelled as the map
 * spells it, and each block's places counted.
 */
public record CheckedPlan(UUID layoutVersionId, List<Block> blocks, Map<UUID, String> categoryColours) {

    /** A plan whose colours were not sent: the stored ones are kept. */
    public CheckedPlan(UUID layoutVersionId, List<Block> blocks) {
        this(layoutVersionId, blocks, null);
    }

    /**
     * One checked block. {@code id} is the kept block's id, null for a new one.
     * {@code places} are the map's row labels (ROWS), seat keys (SEATS) or unit
     * codes (UNITS), and null for SECTION. {@code capacity} is set for a
     * BY_COUNT block only. {@code placeCount} is how many places it sells.
     */
    public record Block(int position, UUID id, UUID categoryId, PlanBlockKind kind, SellMode sellMode,
                        String sectionCode, List<String> places, Integer capacity, int placeCount) {

        public boolean countBlock() {
            return sellMode == SellMode.BY_COUNT;
        }
    }

    /** How many places each ticket type gets, in plan order. */
    public Map<UUID, Integer> placesByCategory() {
        Map<UUID, Integer> byCategory = new LinkedHashMap<>();
        for (Block block : blocks) {
            byCategory.merge(block.categoryId(), block.placeCount(), Integer::sum);
        }
        return byCategory;
    }

    public int totalPlaces() {
        return blocks.stream().mapToInt(Block::placeCount).sum();
    }
}
