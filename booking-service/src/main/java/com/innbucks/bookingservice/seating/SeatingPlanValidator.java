package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Checks a seating plan against its approved map (TIC-6).
 *
 * <ul>
 *   <li>Every ticket type is one of the event's, every section, row, seat and
 *       unit is on the map.</li>
 *   <li>A block fits its section: a standing section is sold by count
 *       ({@code SECTION}, with an optional capacity), a seated one by seat
 *       ({@code SECTION}, {@code ROWS}, {@code SEATS}), a units one by unit
 *       ({@code SECTION}, {@code UNITS}).</li>
 *   <li>No seat or unit is in two blocks, and the count blocks on one standing
 *       section add up to no more than its approved capacity.</li>
 *   <li>A crew seat or unit is never sold: a block naming one is refused, and a
 *       whole section or row leaves it out. A seat in no block is never on
 *       sale either.</li>
 *   <li>A block sells BY_SEAT or BY_COUNT (TIC-36): a standing section only by
 *       count, a units section only by unit (BY_SEAT), a seated section either
 *       way (BY_COUNT is unreserved seating: its seats, none named).</li>
 *   <li>The plan sells no more places than the event's capacity, when known.</li>
 * </ul>
 *
 * <p>Every problem comes back at once, keyed by its place
 * ({@code blocks[2].seats[0]}), as one 400 {@code SEATING_PLAN_INVALID} with
 * the problems in {@code data.blocks}; at most {@link #MAX_ERRORS}.
 */
public final class SeatingPlanValidator {

    public static final String INVALID = "SEATING_PLAN_INVALID";
    public static final int MAX_BLOCKS = 500;

    /** A ticket type's colour on the plan (TIC-133). */
    static final Pattern COLOUR = Pattern.compile("#[0-9A-Fa-f]{6}");
    public static final int MAX_ERRORS = 100;

    private SeatingPlanValidator() {
    }

    /**
     * The plan, checked: codes as the map spells them and every block's places
     * counted. Throws {@link ApiProblemException} (400 {@value #INVALID}) with
     * every problem otherwise.
     *
     * @param eventCategories the event's ticket types (seat-service category ids)
     */
    public static CheckedPlan check(PlanRequest request, SeatingMap map, Set<UUID> eventCategories) {
        return check(request, map, eventCategories, null);
    }

    /**
     * As {@link #check(PlanRequest, SeatingMap, Set)}, and the plan's places
     * must fit {@code eventCapacity} (the event's total capacity; null = not
     * checked).
     */
    public static CheckedPlan check(PlanRequest request, SeatingMap map, Set<UUID> eventCategories,
                                    Integer eventCapacity) {
        Errors errors = new Errors();
        List<PlanRequest.Block> blocks = request == null || request.blocks() == null ? List.of() : request.blocks();
        UUID versionId = request == null ? null : request.layoutVersionId();
        if (versionId == null) {
            errors.add("layoutVersionId", "Choose the seating layout version to sell on.");
        } else if (!versionId.equals(map.versionId())) {
            errors.add("layoutVersionId", "This plan was checked against another layout version.");
        }
        if (blocks.isEmpty()) {
            errors.add("blocks", "Add at least one block.");
        } else if (blocks.size() > MAX_BLOCKS) {
            errors.add("blocks", "A seating plan can have at most " + MAX_BLOCKS + " blocks.");
            throw errors.failure();
        }

        Map<String, Integer> placeOwner = new HashMap<>();
        Map<String, Integer> countBySection = new LinkedHashMap<>();
        Map<UUID, Integer> idOwner = new HashMap<>();
        List<CheckedPlan.Block> checked = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            PlanRequest.Block requested = blocks.get(i);
            if (requested != null && requested.id() != null) {
                Integer first = idOwner.putIfAbsent(requested.id(), i);
                if (first != null) {
                    errors.add("blocks[" + i + "].id", "This block is already in the plan as blocks[" + first + "].");
                    continue;
                }
            }
            CheckedPlan.Block block = checkBlock(i, requested, map, eventCategories, placeOwner, errors);
            if (block == null) {
                continue;
            }
            checked.add(block);
            if (block.countBlock() && map.section(block.sectionCode()).type() == SeatingMap.SectionType.STANDING) {
                SeatingMap.Section section = map.section(block.sectionCode());
                int total = countBySection.merge(section.code(), block.capacity(), Integer::sum);
                if (total > section.capacity()) {
                    errors.add("blocks[" + i + "].capacity", "The blocks on section " + section.code()
                            + " add up to " + total + " places, more than its " + section.capacity() + ".");
                }
            }
        }
        if (errors.isEmpty() && eventCapacity != null) {
            int total = checked.stream().mapToInt(CheckedPlan.Block::placeCount).sum();
            if (total > eventCapacity) {
                errors.add("capacity", "The plan sells " + total + " places, more than the event's capacity of "
                        + eventCapacity + ". Raise the event's capacity or sell fewer places.");
            }
        }
        Map<UUID, String> colours = colours(request == null ? null : request.categoryColours(), checked, errors);
        List<PlanFeature> features = features(request == null ? null : request.features(), errors);
        if (!errors.isEmpty()) {
            throw errors.failure();
        }
        return new CheckedPlan(versionId, List.copyOf(checked), colours, features);
    }

    public static final int MAX_FEATURES = 200;
    static final int MIN_SHAPE_POINTS = 3;
    static final int MAX_SHAPE_POINTS = 200;
    static final int MAX_NAME_LENGTH = 100;

    /**
     * The event's own features (TIC-141), checked by the rules a layout's
     * features follow in event-service ({@code LayoutValidator.features}):
     * keep the two in step. Null when none were sent (the plan keeps its own).
     * Types are stored upper case; names trimmed.
     */
    private static List<PlanFeature> features(List<PlanFeature> sent, Errors errors) {
        if (sent == null) {
            return null;
        }
        if (sent.size() > MAX_FEATURES) {
            errors.add("features", "A plan can have at most " + MAX_FEATURES + " features.");
            return null;
        }
        List<PlanFeature> out = new ArrayList<>();
        for (int i = 0; i < sent.size(); i++) {
            String path = "features[" + i + "]";
            PlanFeature f = sent.get(i);
            if (f == null) {
                errors.add(path, "A feature is required.");
                continue;
            }
            String type = f.type() == null ? null : f.type().trim().toUpperCase(java.util.Locale.ROOT);
            if (type == null || type.isEmpty()) {
                errors.add(path + ".type", "Choose the feature's type, e.g. PITCH, STAGE or LABEL.");
                continue;
            }
            if (!PlanFeature.TYPES.contains(type)) {
                errors.add(path + ".type", "Unknown value \"" + f.type().trim() + "\". Use one of: "
                        + PlanFeature.TYPE_LIST + ".");
                continue;
            }
            boolean ok = true;
            if (PlanFeature.LABEL.equals(type)) {
                ok &= name(f.name(), path + ".name", errors);
                if (f.at() == null) {
                    errors.add(path + ".at", "A label needs the point its text sits at.");
                    ok = false;
                } else {
                    ok &= point(f.at(), path + ".at", errors);
                }
                if (f.shape() != null) {
                    errors.add(path + ".shape", "A label is a point: use at, not shape.");
                    ok = false;
                }
            } else {
                if (f.name() != null) {
                    ok &= name(f.name(), path + ".name", errors);
                }
                ok &= shape(f.shape(), path + ".shape", errors);
                if (f.at() != null) {
                    errors.add(path + ".at", "Only a label has at; this feature is drawn by its shape.");
                    ok = false;
                }
            }
            if (PlanFeature.LABEL.equals(type)) {
                if (f.heightMetres() != null) {
                    errors.add(path + ".heightMetres", "A label has no height.");
                    ok = false;
                }
                if (f.baseMetres() != null) {
                    errors.add(path + ".baseMetres", "A label has no height.");
                    ok = false;
                }
            } else {
                ok &= metres(f.heightMetres(), path + ".heightMetres", errors);
                ok &= metres(f.baseMetres(), path + ".baseMetres", errors);
            }
            if (ok) {
                out.add(new PlanFeature(type, f.name() == null ? null : f.name().trim(),
                        f.shape() == null ? null : List.copyOf(f.shape()), f.at(),
                        Boolean.TRUE.equals(f.above()) ? Boolean.TRUE : null, f.heightMetres(), f.baseMetres()));
            }
        }
        return List.copyOf(out);
    }

    /** An optional height in metres (TIC-144): 0 to {@link PlanFeature#MAX_METRES}. */
    private static boolean metres(Double value, String path, Errors errors) {
        if (value == null) {
            return true;
        }
        if (value.isNaN() || value < 0 || value > PlanFeature.MAX_METRES) {
            errors.add(path, "Give a height between 0 and 100 metres.");
            return false;
        }
        return true;
    }

    private static boolean shape(List<SeatingMapContent.Point> shape, String path, Errors errors) {
        if (shape == null || shape.size() < MIN_SHAPE_POINTS || shape.size() > MAX_SHAPE_POINTS) {
            errors.add(path, "A shape needs " + MIN_SHAPE_POINTS + " to " + MAX_SHAPE_POINTS + " points.");
            return false;
        }
        for (int i = 0; i < shape.size(); i++) {
            if (!point(shape.get(i), path + "[" + i + "]", errors)) {
                return false;
            }
        }
        return true;
    }

    private static boolean point(SeatingMapContent.Point point, String path, Errors errors) {
        if (!SeatingMap.onMap(point)) {
            errors.add(path, "A point needs x and y between 0 and 1.");
            return false;
        }
        return true;
    }

    private static boolean name(String name, String path, Errors errors) {
        if (name == null || name.isBlank()) {
            errors.add(path, "A name is required.");
            return false;
        }
        if (name.trim().length() > MAX_NAME_LENGTH) {
            errors.add(path, "Use at most " + MAX_NAME_LENGTH + " characters.");
            return false;
        }
        return true;
    }

    /**
     * A standing zone (TIC-141): a name and an outline that lies inside its
     * section, on a block selling by count on a standing section. Null zone
     * fields are fine; problems are recorded.
     */
    private static boolean zone(int i, PlanRequest.Block block, SeatingMap map, SeatingMap.Section section,
                                Errors errors) {
        if (block.zoneName() == null && block.zoneShape() == null) {
            return true;
        }
        String path = "blocks[" + i + "]";
        boolean ok = true;
        if (block.zoneName() != null) {
            ok = name(block.zoneName(), path + ".zoneName", errors);
        }
        if (block.zoneShape() != null && shape(block.zoneShape(), path + ".zoneShape", errors)) {
            List<SeatingMapContent.Point> outline = map.outlineOf(section.code());
            if (outline.size() < MIN_SHAPE_POINTS) {
                errors.add(path + ".zoneShape", "Section " + section.code() + " has no outline on the map, so a "
                        + "zone can't be drawn in it.");
                ok = false;
            } else if (!PlanGeometry.inside(block.zoneShape(), outline)) {
                errors.add(path + ".zoneShape", "The zone must lie inside section " + section.code() + ".");
                ok = false;
            }
        } else if (block.zoneShape() != null) {
            ok = false;
        }
        return ok;
    }

    /**
     * The ticket type colours (TIC-133): each a ticket type the plan sells, as
     * {@code #rrggbb}, stored lower case. Null when none were sent (the plan
     * keeps its own).
     */
    private static Map<UUID, String> colours(Map<UUID, String> sent, List<CheckedPlan.Block> checked, Errors errors) {
        if (sent == null) {
            return null;
        }
        Set<UUID> onPlan = new HashSet<>();
        checked.forEach(b -> onPlan.add(b.categoryId()));
        Map<UUID, String> out = new LinkedHashMap<>();
        for (Map.Entry<UUID, String> e : sent.entrySet()) {
            if (e.getKey() == null) {
                errors.add("categoryColours", "Name each ticket type by its id.");
                continue;
            }
            String path = "categoryColours." + e.getKey();
            if (!onPlan.contains(e.getKey())) {
                errors.add(path, "This ticket type isn't sold on the plan.");
            } else if (e.getValue() == null || !COLOUR.matcher(e.getValue().trim()).matches()) {
                errors.add(path, "Use a colour like #3b82f6.");
            } else {
                out.put(e.getKey(), e.getValue().trim().toLowerCase(java.util.Locale.ROOT));
            }
        }
        return out;
    }

    private static CheckedPlan.Block checkBlock(int i, PlanRequest.Block block, SeatingMap map,
                                                Set<UUID> eventCategories, Map<String, Integer> placeOwner,
                                                Errors errors) {
        String path = "blocks[" + i + "]";
        if (block == null) {
            errors.add(path, "A block can't be empty.");
            return null;
        }
        boolean ok = true;
        if (block.categoryId() == null) {
            errors.add(path + ".categoryId", "Choose the ticket type this block sells.");
            ok = false;
        } else if (eventCategories == null || !eventCategories.contains(block.categoryId())) {
            errors.add(path + ".categoryId", "This ticket type isn't one of this event's.");
            ok = false;
        }
        if (block.kind() == null) {
            errors.add(path + ".kind", "Choose what the block covers: SECTION, ROWS, SEATS or UNITS.");
            ok = false;
        }
        SeatingMap.Section section = null;
        if (block.sectionCode() == null || block.sectionCode().isBlank()) {
            errors.add(path + ".sectionCode", "Choose a section.");
            ok = false;
        } else {
            section = map.section(block.sectionCode());
            if (section == null) {
                errors.add(path + ".sectionCode", "The map has no section \"" + block.sectionCode().trim() + "\".");
                ok = false;
            }
        }
        if (block.kind() != PlanBlockKind.ROWS && block.rows() != null) {
            errors.add(path + ".rows", "Only a ROWS block lists rows.");
            ok = false;
        }
        if (block.kind() != PlanBlockKind.SEATS && block.seats() != null) {
            errors.add(path + ".seats", "Only a SEATS block lists seats.");
            ok = false;
        }
        if (block.kind() != PlanBlockKind.UNITS && block.units() != null) {
            errors.add(path + ".units", "Only a UNITS block lists units.");
            ok = false;
        }
        if (section == null || block.kind() == null) {
            return null;
        }
        if (section.type() != SeatingMap.SectionType.STANDING
                && (block.zoneName() != null || block.zoneShape() != null)) {
            errors.add(path + (block.zoneName() != null ? ".zoneName" : ".zoneShape"),
                    "Only a block on a standing section has a zone.");
            ok = false;
        }
        if (section.type() != SeatingMap.SectionType.STANDING && block.capacity() != null) {
            errors.add(path + ".capacity", "Only a block on a standing section takes a capacity; this block sells "
                    + (section.type() == SeatingMap.SectionType.UNITS ? "its units." : "its seats."));
            ok = false;
        }
        return switch (section.type()) {
            case STANDING -> standing(i, block, map, section, ok, errors);
            case SEATED -> seated(i, block, section, ok, placeOwner, errors);
            case UNITS -> units(i, block, section, ok, placeOwner, errors);
            case DECK -> deck(i, block, section, ok, placeOwner, errors);
        };
    }

    /**
     * A vehicle's deck (TIC-74): sold whole (SECTION) or by the seats listed
     * (SEATS, keys like {@code L:12}); BY_SEAT unless asked BY_COUNT (free
     * seating). Crew seats are never sold.
     */
    private static CheckedPlan.Block deck(int i, PlanRequest.Block block, SeatingMap.Section section, boolean ok,
                                          Map<String, Integer> placeOwner, Errors errors) {
        String path = "blocks[" + i + "]";
        if (block.kind() == PlanBlockKind.ROWS || block.kind() == PlanBlockKind.UNITS) {
            errors.add(path + ".kind", "Deck " + section.code() + " is sold whole or by seat: use a SECTION or "
                    + "SEATS block.");
            return null;
        }
        if (block.kind() == PlanBlockKind.SECTION) {
            List<String> keys = section.sellableDeckKeys();
            if (keys.isEmpty()) {
                errors.add(path, "This block has no seat to sell.");
                return null;
            }
            if (claimedElsewhere(keys, i, placeOwner, path, errors)) {
                ok = false;
            }
            return ok ? seatedBlock(i, block, section, null, keys.size()) : null;
        }
        if (block.seats() == null || block.seats().isEmpty()) {
            errors.add(path + ".seats", "List at least one seat.");
            return null;
        }
        List<String> places = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int j = 0; j < block.seats().size(); j++) {
            String at = path + ".seats[" + j + "]";
            String key = deckSeatKey(block.seats().get(j), section, at, errors);
            if (key == null) {
                ok = false;
            } else if (!seen.add(key)) {
                errors.add(at, "Seat " + key + " is listed twice.");
                ok = false;
            } else if (claimedElsewhere(key, i, placeOwner, at, errors)) {
                ok = false;
            } else {
                places.add(key);
            }
        }
        if (ok && places.isEmpty()) {
            errors.add(path, "This block has no seat to sell.");
        }
        return ok && !places.isEmpty() ? seatedBlock(i, block, section, List.copyOf(places), places.size()) : null;
    }

    /** A typed vehicle seat key ({@code l:12a}) as the map spells it, or null (with the reason recorded). */
    private static String deckSeatKey(String typed, SeatingMap.Section section, String at, Errors errors) {
        String[] parts = typed == null ? new String[0] : typed.trim().split(":", -1);
        if (parts.length != 2) {
            errors.add(at, "Write a seat as deck:number, like " + section.code() + ":12.");
            return null;
        }
        if (!SeatingMap.upper(parts[0]).equals(SeatingMap.upper(section.code()))) {
            errors.add(at, "Seat " + typed.trim() + " isn't on deck " + section.code() + ".");
            return null;
        }
        SeatingMap.DeckSeat seat = section.deckSeat(parts[1]);
        if (seat == null) {
            errors.add(at, "Deck " + section.code() + " has no seat \"" + parts[1].trim() + "\".");
            return null;
        }
        String key = SeatingMap.deckSeatKey(section.code(), seat.number());
        if (seat.crew()) {
            errors.add(at, "Seat " + key + " is for crew and is never sold.");
            return null;
        }
        return key;
    }

    private static CheckedPlan.Block standing(int i, PlanRequest.Block block, SeatingMap map,
                                              SeatingMap.Section section, boolean ok, Errors errors) {
        String path = "blocks[" + i + "]";
        if (block.sellMode() == SellMode.BY_SEAT) {
            errors.add(path + ".sellMode", "Section " + section.code() + " is standing and has no seats, so it is "
                    + "sold BY_COUNT.");
            return null;
        }
        if (block.kind() != PlanBlockKind.SECTION) {
            errors.add(path + ".kind", "Section " + section.code() + " is standing, so it is sold by count: use a "
                    + "SECTION block.");
            return null;
        }
        int capacity = block.capacity() == null ? section.capacity() : block.capacity();
        if (capacity < 1) {
            errors.add(path + ".capacity", "A block must sell at least 1 place.");
            return null;
        }
        if (capacity > section.capacity()) {
            errors.add(path + ".capacity", "Section " + section.code() + " holds " + section.capacity()
                    + " places, so a block on it can't sell " + capacity + ".");
            return null;
        }
        ok &= zone(i, block, map, section, errors);
        return ok ? new CheckedPlan.Block(i, block.id(), block.categoryId(), PlanBlockKind.SECTION,
                SellMode.BY_COUNT, section.code(), null, capacity, capacity,
                block.zoneName() == null ? null : block.zoneName().trim(),
                block.zoneShape() == null ? null : List.copyOf(block.zoneShape())) : null;
    }

    private static CheckedPlan.Block seated(int i, PlanRequest.Block block, SeatingMap.Section section, boolean ok,
                                            Map<String, Integer> placeOwner, Errors errors) {
        String path = "blocks[" + i + "]";
        List<String> keys = new ArrayList<>();
        List<String> places = null;
        switch (block.kind()) {
            case SECTION -> keys.addAll(section.sellableSeatKeys());
            case ROWS -> {
                places = new ArrayList<>();
                if (block.rows() == null || block.rows().isEmpty()) {
                    errors.add(path + ".rows", "List at least one row.");
                    return null;
                }
                Set<String> seen = new HashSet<>();
                for (int j = 0; j < block.rows().size(); j++) {
                    String label = block.rows().get(j);
                    SeatingMap.Row row = section.row(label);
                    if (row == null) {
                        errors.add(path + ".rows[" + j + "]", "Section " + section.code() + " has no row \""
                                + (label == null ? "" : label.trim()) + "\".");
                        ok = false;
                    } else if (!seen.add(row.label())) {
                        errors.add(path + ".rows[" + j + "]", "Row " + row.label() + " is listed twice.");
                        ok = false;
                    } else {
                        places.add(row.label());
                        row.addSellableKeys(section.code(), keys);
                    }
                }
            }
            case SEATS -> {
                places = new ArrayList<>();
                if (block.seats() == null || block.seats().isEmpty()) {
                    errors.add(path + ".seats", "List at least one seat.");
                    return null;
                }
                Set<String> seen = new HashSet<>();
                for (int j = 0; j < block.seats().size(); j++) {
                    String key = seatKey(block.seats().get(j), section, path + ".seats[" + j + "]", errors);
                    if (key == null) {
                        ok = false;
                    } else if (!seen.add(key)) {
                        errors.add(path + ".seats[" + j + "]", "Seat " + key + " is listed twice.");
                        ok = false;
                    } else if (claimedElsewhere(key, i, placeOwner, path + ".seats[" + j + "]", errors)) {
                        ok = false;
                    } else {
                        places.add(key);
                    }
                }
                if (ok && places.isEmpty()) {
                    errors.add(path, "This block has no seat to sell.");
                }
                return ok && !places.isEmpty() ? seatedBlock(i, block, section, List.copyOf(places), places.size())
                        : null;
            }
            case UNITS -> {
                errors.add(path + ".kind", "Section " + section.code() + " is seated, so it is sold by seat: use a "
                        + "SECTION, ROWS or SEATS block.");
                return null;
            }
        }
        if (keys.isEmpty()) {
            errors.add(path, "This block has no seat to sell.");
            return null;
        }
        if (claimedElsewhere(keys, i, placeOwner, path, errors)) {
            ok = false;
        }
        return ok ? seatedBlock(i, block, section, places == null ? null : List.copyOf(places), keys.size()) : null;
    }

    /** A seated block sells BY_SEAT unless asked BY_COUNT (unreserved seating: its seats, none named). */
    private static CheckedPlan.Block seatedBlock(int i, PlanRequest.Block block, SeatingMap.Section section,
                                                 List<String> places, int seats) {
        SellMode mode = block.sellMode() == null ? SellMode.BY_SEAT : block.sellMode();
        return new CheckedPlan.Block(i, block.id(), block.categoryId(), block.kind(), mode, section.code(), places,
                mode == SellMode.BY_COUNT ? seats : null, seats);
    }

    private static CheckedPlan.Block units(int i, PlanRequest.Block block, SeatingMap.Section section, boolean ok,
                                           Map<String, Integer> placeOwner, Errors errors) {
        String path = "blocks[" + i + "]";
        if (block.sellMode() == SellMode.BY_COUNT) {
            errors.add(path + ".sellMode", "Section " + section.code() + " is sold by unit, each unit whole, so it is "
                    + "sold BY_SEAT.");
            return null;
        }
        if (block.kind() == PlanBlockKind.SECTION) {
            List<String> keys = section.sellableUnitKeys();
            if (keys.isEmpty()) {
                errors.add(path, "This block has no unit to sell.");
                return null;
            }
            if (claimedElsewhere(keys, i, placeOwner, path, errors)) {
                return null;
            }
            return ok ? new CheckedPlan.Block(i, block.id(), block.categoryId(), PlanBlockKind.SECTION,
                    SellMode.BY_SEAT, section.code(), null, null, keys.size()) : null;
        }
        if (block.kind() != PlanBlockKind.UNITS) {
            errors.add(path + ".kind", "Section " + section.code() + " is sold by unit (each sold whole): use a "
                    + "SECTION or UNITS block.");
            return null;
        }
        if (block.units() == null || block.units().isEmpty()) {
            errors.add(path + ".units", "List at least one unit.");
            return null;
        }
        List<String> places = new ArrayList<>();
        for (int j = 0; j < block.units().size(); j++) {
            String code = block.units().get(j);
            String at = path + ".units[" + j + "]";
            SeatingMap.Unit unit = section.unit(code);
            if (unit == null) {
                errors.add(at, "Section " + section.code() + " has no unit \"" + (code == null ? "" : code.trim())
                        + "\".");
                ok = false;
            } else if (unit.crew()) {
                errors.add(at, "Unit " + SeatingMap.unitKey(section.code(), unit.code())
                        + " is for crew and is never sold.");
                ok = false;
            } else if (places.contains(unit.code())) {
                errors.add(at, "Unit " + unit.code() + " is listed twice.");
                ok = false;
            } else if (claimedElsewhere(SeatingMap.unitKey(section.code(), unit.code()), i, placeOwner, at, errors)) {
                ok = false;
            } else {
                places.add(unit.code());
            }
        }
        return ok ? new CheckedPlan.Block(i, block.id(), block.categoryId(), PlanBlockKind.UNITS,
                SellMode.BY_SEAT, section.code(), List.copyOf(places), null, places.size()) : null;
    }

    /**
     * Whether a checked BY_SEAT block still sells this place (a seat key or a
     * unit key, as stored on a claim): it is on the map, not for crew, and in
     * the block. Used to keep a block's taken places when a plan changes.
     */
    public static boolean covers(SeatingMap map, CheckedPlan.Block block, String placeKey) {
        if (placeKey == null || block.countBlock()) {
            return false;
        }
        String[] parts = placeKey.split(":", -1);
        SeatingMap.Section section = map.section(parts[0]);
        if (section == null || !section.code().equals(block.sectionCode())) {
            return false;
        }
        if (section.type() == SeatingMap.SectionType.DECK) {
            if (parts.length != 2) {
                return false;
            }
            SeatingMap.DeckSeat seat = section.deckSeat(parts[1]);
            return seat != null && !seat.crew() && (block.kind() == PlanBlockKind.SECTION
                    || (block.kind() == PlanBlockKind.SEATS
                    && block.places().contains(SeatingMap.deckSeatKey(section.code(), seat.number()))));
        }
        if (section.type() == SeatingMap.SectionType.UNITS) {
            if (parts.length != 2) {
                return false;
            }
            SeatingMap.Unit unit = section.unit(parts[1]);
            return unit != null && !unit.crew()
                    && (block.kind() == PlanBlockKind.SECTION || block.places().contains(unit.code()));
        }
        if (parts.length != 3) {
            return false;
        }
        SeatingMap.Row row = section.row(parts[1]);
        int number;
        try {
            number = Integer.parseInt(parts[2]);
        } catch (NumberFormatException e) {
            return false;
        }
        if (row == null || !row.has(number) || row.isCrew(number)) {
            return false;
        }
        return switch (block.kind()) {
            case SECTION -> true;
            case ROWS -> block.places().contains(row.label());
            case SEATS -> block.places().contains(SeatingMap.seatKey(section.code(), row.label(), number));
            case UNITS -> false;
        };
    }

    /** A typed seat key as the map spells it, or null (with the reason recorded). */
    private static String seatKey(String typed, SeatingMap.Section section, String at, Errors errors) {
        String[] parts = typed == null ? new String[0] : typed.trim().split(":", -1);
        if (parts.length != 3) {
            errors.add(at, "Write a seat as section:row:number, like " + section.code() + ":A:12.");
            return null;
        }
        if (!SeatingMap.upper(parts[0]).equals(SeatingMap.upper(section.code()))) {
            errors.add(at, "Seat " + typed.trim() + " isn't in section " + section.code() + ".");
            return null;
        }
        SeatingMap.Row row = section.row(parts[1]);
        if (row == null) {
            errors.add(at, "Section " + section.code() + " has no row \"" + parts[1].trim() + "\".");
            return null;
        }
        int number;
        try {
            number = Integer.parseInt(parts[2].trim());
        } catch (NumberFormatException e) {
            errors.add(at, "\"" + parts[2].trim() + "\" isn't a seat number.");
            return null;
        }
        if (!row.has(number)) {
            errors.add(at, "Section " + section.code() + " row " + row.label() + " has no seat " + number + ".");
            return null;
        }
        String key = SeatingMap.seatKey(section.code(), row.label(), number);
        if (row.isCrew(number)) {
            errors.add(at, "Seat " + key + " is for crew and is never sold.");
            return null;
        }
        return key;
    }

    private static boolean claimedElsewhere(String key, int block, Map<String, Integer> placeOwner, String at,
                                            Errors errors) {
        Integer owner = placeOwner.putIfAbsent(key, block);
        if (owner != null && owner != block) {
            errors.add(at, alreadyIn(key, owner));
            return true;
        }
        return false;
    }

    /** Claims every key for this block; reports the first one another block has. */
    private static boolean claimedElsewhere(List<String> keys, int block, Map<String, Integer> placeOwner,
                                            String at, Errors errors) {
        String clash = null;
        int owner = -1;
        for (String key : keys) {
            Integer existing = placeOwner.putIfAbsent(key, block);
            if (existing != null && existing != block && clash == null) {
                clash = key;
                owner = existing;
            }
        }
        if (clash != null) {
            errors.add(at, alreadyIn(clash, owner));
            return true;
        }
        return false;
    }

    private static String alreadyIn(String key, int owner) {
        return (key.chars().filter(c -> c == SeatingMap.SEPARATOR).count() == 2 ? "Seat " : "Unit ") + key
                + " is already in blocks[" + owner + "]. A place can be in one block only.";
    }

    private static final class Errors {
        private final Map<String, String> byPlace = new LinkedHashMap<>();
        private int more;

        void add(String place, String message) {
            if (byPlace.containsKey(place)) {
                return;
            }
            if (byPlace.size() >= MAX_ERRORS) {
                more++;
                return;
            }
            byPlace.put(place, message);
        }

        boolean isEmpty() {
            return byPlace.isEmpty();
        }

        ApiProblemException failure() {
            Map<String, String> problems = new LinkedHashMap<>(byPlace);
            if (more > 0) {
                problems.put("more", "And " + more + " more problems. Fix these and check again.");
            }
            return new ApiProblemException(HttpStatus.BAD_REQUEST, INVALID, "The seating plan doesn't fit the map.",
                    Map.of("blocks", problems));
        }
    }
}
