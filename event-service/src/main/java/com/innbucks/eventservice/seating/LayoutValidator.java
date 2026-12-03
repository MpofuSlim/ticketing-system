package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.exception.FieldErrorsException;
import com.innbucks.eventservice.seating.LayoutContent.Cell;
import com.innbucks.eventservice.seating.LayoutContent.CellType;
import com.innbucks.eventservice.seating.LayoutContent.Deck;
import com.innbucks.eventservice.seating.LayoutContent.Feature;
import com.innbucks.eventservice.seating.LayoutContent.FeatureType;
import com.innbucks.eventservice.seating.LayoutContent.Gate;
import com.innbucks.eventservice.seating.LayoutContent.Numbering;
import com.innbucks.eventservice.seating.LayoutContent.Point;
import com.innbucks.eventservice.seating.LayoutContent.Row;
import com.innbucks.eventservice.seating.LayoutContent.Section;
import com.innbucks.eventservice.seating.LayoutContent.Unit;
import com.innbucks.eventservice.seating.LayoutContent.Vehicle;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Whether a layout document is a layout (TIC-34). Every problem is collected
 * and returned at once, keyed by its place in the document
 * ({@code sections[2].rows[0].seatTo}), as one 400 "Validation failed", the
 * shape bean validation already answers with. At most {@link #MAX_ERRORS} are
 * listed, so a broken 60,000-seat upload cannot build a huge answer.
 *
 * <p>Limits keep one document bounded: a layout this validator accepts has at
 * most {@link #MAX_SEATS} seats, so saving, copying and enumerating its keys
 * is always cheap.
 */
public final class LayoutValidator {

    public static final int MAX_ERRORS = 100;
    public static final int MAX_GATES = 100;
    public static final int MAX_SECTIONS = 500;
    public static final int MAX_ROWS_PER_SECTION = 300;
    public static final int MAX_SEATS_PER_ROW = 1000;
    public static final int MAX_SEAT_NUMBER = 9999;
    public static final int MAX_UNITS_PER_SECTION = 500;
    public static final int MAX_UNIT_CAPACITY = 100;
    public static final int MAX_SECTION_CAPACITY = 200_000;
    public static final int MAX_SEATS = 150_000;
    public static final int MAX_TOTAL_CAPACITY = 500_000;
    public static final int MIN_SHAPE_POINTS = 3;
    public static final int MAX_SHAPE_POINTS = 200;
    public static final int MAX_NAME_LENGTH = 100;
    /** Features inside a venue (TIC-138): drawn, never sold. */
    public static final int MAX_FEATURES = 200;
    /** A map's real width (TIC-144): a small club to a large stadium and its grounds. */
    public static final double MIN_WIDTH_METRES = 5;
    public static final double MAX_WIDTH_METRES = 2000;
    /** The highest a section's front row, or a feature, may be, or a feature be tall (TIC-144). */
    public static final double MAX_HEIGHT_METRES = 100;
    /** How much a row may rise above the one in front (TIC-144). */
    public static final double MAX_ROW_RISE_METRES = 2;

    /** A vehicle (TIC-74): 1 or 2 decks, each at most 30 rows by 7 columns, at most 120 seats. */
    public static final int MAX_DECKS = 2;
    public static final int MAX_GRID_ROWS = 30;
    public static final int MAX_GRID_COLUMNS = 7;
    public static final int MAX_VEHICLE_SEATS = 120;
    /** The lower deck, and the only deck of a one-deck vehicle. */
    public static final String LOWER_DECK = "L";
    public static final String UPPER_DECK = "U";

    /** Section, gate and unit codes: they become part of seat keys, so no separator and no spaces. */
    static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,15}");
    static final Pattern ROW_LABEL = Pattern.compile("[A-Za-z0-9]{1,8}");

    /** A vehicle seat number, as the operator typed it: it is printed on the ticket. */
    static final Pattern SEAT_NUMBER = Pattern.compile("[A-Za-z0-9]{1,4}");

    static final String CODE_RULE = "Use 1 to 16 letters, digits or hyphens, starting with a letter or digit.";
    static final String ROW_RULE = "Use 1 to 8 letters or digits.";

    private LayoutValidator() {
    }

    /** Throws {@link FieldErrorsException} listing every problem, or returns when the layout is valid. */
    public static void validate(LayoutContent content) {
        Map<String, String> problems = problems(content);
        if (!problems.isEmpty()) {
            throw new FieldErrorsException(problems);
        }
    }

    /** Every problem, in document order; empty when the layout is valid. */
    public static Map<String, String> problems(LayoutContent content) {
        Errors errors = new Errors();
        if (content == null) {
            errors.add("content", "A layout is required.");
            return errors.map;
        }
        if (content.schemaVersion() != null && content.schemaVersion() != LayoutContent.SCHEMA_VERSION) {
            errors.add("schemaVersion", "Only version " + LayoutContent.SCHEMA_VERSION + " is supported.");
        }
        if (content.vehicle() != null) {
            if (content.gates() != null) {
                errors.add("gates", "A vehicle layout has no gates.");
            }
            if (content.sections() != null) {
                errors.add("sections", "A vehicle layout has decks, not sections.");
            }
            if (content.features() != null) {
                errors.add("features", "A vehicle layout has no features.");
            }
            if (content.scale() != null) {
                errors.add("scale", "A vehicle layout has no scale: apps draw its seat grid.");
            }
            vehicle(content.vehicle(), errors);
            return errors.map;
        }
        Set<String> gateCodes = gates(content.gates(), errors);
        sections(content.sections(), gateCodes, errors);
        features(content.features(), "features", errors);
        scale(content.scale(), errors);
        return errors.map;
    }

    /** How many metres the map's width covers (TIC-144). Optional; when sent, the width is required. */
    private static void scale(LayoutContent.Scale scale, Errors errors) {
        if (scale == null) {
            return;
        }
        Double width = scale.widthMetres();
        if (width == null || width.isNaN() || width < MIN_WIDTH_METRES || width > MAX_WIDTH_METRES) {
            errors.add("scale.widthMetres", "Give the map's width in metres, between 5 and 2000.");
        }
    }

    /**
     * How a section rises (TIC-144). Optional; when sent, it needs at least
     * one of its two heights. A standing section has no rows, so a row rise
     * there is refused rather than ignored.
     */
    private static void rake(Section section, String path, Errors errors) {
        LayoutContent.Rake rake = section.rake();
        if (rake == null) {
            return;
        }
        if (rake.frontHeightMetres() == null && rake.rowRiseMetres() == null) {
            errors.add(path + ".rake", "Give frontHeightMetres, rowRiseMetres or both, or leave rake out.");
            return;
        }
        if (rake.frontHeightMetres() != null) {
            metres(rake.frontHeightMetres(), MAX_HEIGHT_METRES, path + ".rake.frontHeightMetres",
                    "The front row's height must be between 0 and 100 metres.", errors);
        }
        if (rake.rowRiseMetres() != null) {
            if (section.type() == LayoutContent.SectionType.STANDING) {
                errors.add(path + ".rake.rowRiseMetres", "A standing section has no rows to rise.");
            } else {
                metres(rake.rowRiseMetres(), MAX_ROW_RISE_METRES, path + ".rake.rowRiseMetres",
                        "Each row may rise between 0 and 2 metres.", errors);
            }
        }
    }

    private static void metres(Double value, double max, String path, String message, Errors errors) {
        if (value == null || value.isNaN() || value < 0 || value > max) {
            errors.add(path, message);
        }
    }

    /**
     * Features inside the venue (TIC-138), also used for an event's own on its
     * seating plan. A {@code LABEL} is a name at a point; every other type is
     * an outline with an optional name. Never sold, so there is nothing else
     * to check: features may overlap each other and the sections.
     */
    public static Map<String, String> featureProblems(List<Feature> features, String base) {
        Errors errors = new Errors();
        features(features, base, errors);
        return errors.map;
    }

    private static void features(List<Feature> features, String base, Errors errors) {
        if (features == null) {
            return;
        }
        if (features.size() > MAX_FEATURES) {
            errors.add(base, "A map can have at most " + MAX_FEATURES + " features.");
            return;
        }
        for (int i = 0; i < features.size() && !errors.full(); i++) {
            String path = base + "[" + i + "]";
            Feature feature = features.get(i);
            if (feature == null) {
                errors.add(path, "A feature is required.");
                continue;
            }
            if (feature.type() == null) {
                errors.add(path + ".type", "Choose the feature's type, e.g. PITCH, STAGE or LABEL.");
                continue;
            }
            if (feature.type() == FeatureType.LABEL) {
                name(feature.name(), path + ".name", errors);
                if (feature.at() == null) {
                    errors.add(path + ".at", "A label needs the point its text sits at.");
                } else {
                    point(feature.at(), path + ".at", errors);
                }
                if (feature.shape() != null) {
                    errors.add(path + ".shape", "A label is a point: use at, not shape.");
                }
                if (feature.heightMetres() != null) {
                    errors.add(path + ".heightMetres", "A label has no height.");
                }
                if (feature.baseMetres() != null) {
                    errors.add(path + ".baseMetres", "A label has no height.");
                }
                continue;
            }
            if (feature.name() != null) {
                name(feature.name(), path + ".name", errors);
            }
            shape(feature.shape(), path + ".shape", errors);
            if (feature.at() != null) {
                errors.add(path + ".at", "Only a label has at; this feature is drawn by its shape.");
            }
            if (feature.heightMetres() != null) {
                metres(feature.heightMetres(), MAX_HEIGHT_METRES, path + ".heightMetres",
                        "Give a height between 0 and 100 metres.", errors);
            }
            if (feature.baseMetres() != null) {
                metres(feature.baseMetres(), MAX_HEIGHT_METRES, path + ".baseMetres",
                        "Give a height between 0 and 100 metres.", errors);
            }
        }
    }

    /**
     * A vehicle (TIC-74): one deck {@code L}, or {@code L} and {@code U}; each
     * a grid of 1 to 30 rows by 1 to 7 columns; each listed cell inside the
     * grid, one per place; every seat numbered, the numbers unique in the
     * vehicle ignoring case. A cell not listed is the aisle.
     */
    private static void vehicle(Vehicle vehicle, Errors errors) {
        String base = "vehicle";
        if (vehicle.type() == null) {
            errors.add(base + ".type", "Choose BUS, MINIBUS or COACH.");
        }
        List<Deck> decks = vehicle.decks();
        if (decks == null || decks.isEmpty() || decks.size() > MAX_DECKS) {
            errors.add(base + ".decks", "A vehicle has one or two decks.");
            return;
        }
        Set<String> deckCodes = new HashSet<>();
        Set<String> numbers = new HashSet<>();
        int seats = 0;
        for (int d = 0; d < decks.size() && !errors.full(); d++) {
            String path = base + ".decks[" + d + "]";
            Deck deck = decks.get(d);
            if (deck == null) {
                errors.add(path, "A deck is required.");
                continue;
            }
            if (!LOWER_DECK.equals(deck.code()) && !UPPER_DECK.equals(deck.code())) {
                errors.add(path + ".code", "Use L for the lower (or only) deck and U for the upper deck.");
            } else if (!deckCodes.add(deck.code())) {
                errors.add(path + ".code", "Another deck already uses this code.");
            } else if (decks.size() == 1 && !LOWER_DECK.equals(deck.code())) {
                errors.add(path + ".code", "A vehicle with one deck uses L.");
            }
            if (deck.name() != null) {
                name(deck.name(), path + ".name", errors);
            }
            seats += cells(deck, path, numbers, errors);
        }
        if (seats == 0 && !errors.full()) {
            errors.add(base + ".decks", "A vehicle needs at least one seat.");
        } else if (seats > MAX_VEHICLE_SEATS) {
            errors.add(base + ".decks", "A vehicle can have at most " + MAX_VEHICLE_SEATS + " seats; this one has "
                    + seats + ".");
        }
    }

    /** Returns the deck's seat count. {@code numbers} collects the seat numbers seen so far, upper-cased. */
    private static int cells(Deck deck, String deckPath, Set<String> numbers, Errors errors) {
        boolean rowsOk = deck.rows() != null && deck.rows() >= 1 && deck.rows() <= MAX_GRID_ROWS;
        boolean columnsOk = deck.columns() != null && deck.columns() >= 1 && deck.columns() <= MAX_GRID_COLUMNS;
        if (!rowsOk) {
            errors.add(deckPath + ".rows", "A deck has between 1 and " + MAX_GRID_ROWS + " rows.");
        }
        if (!columnsOk) {
            errors.add(deckPath + ".columns", "A deck has between 1 and " + MAX_GRID_COLUMNS + " columns.");
        }
        List<Cell> cells = deck.cells();
        if (cells == null || cells.isEmpty()) {
            errors.add(deckPath + ".cells", "A deck needs at least one cell.");
            return 0;
        }
        if (cells.size() > MAX_GRID_ROWS * MAX_GRID_COLUMNS
                || (rowsOk && columnsOk && cells.size() > deck.rows() * deck.columns())) {
            errors.add(deckPath + ".cells", "A deck has more cells listed than its grid holds.");
            return 0;
        }
        Set<Integer> places = new HashSet<>();
        int seats = 0;
        for (int c = 0; c < cells.size() && !errors.full(); c++) {
            String path = deckPath + ".cells[" + c + "]";
            Cell cell = cells.get(c);
            if (cell == null) {
                errors.add(path, "A cell is required.");
                continue;
            }
            boolean rowOk = cell.row() != null && cell.row() >= 1 && (!rowsOk || cell.row() <= deck.rows())
                    && cell.row() <= MAX_GRID_ROWS;
            boolean colOk = cell.col() != null && cell.col() >= 1 && (!columnsOk || cell.col() <= deck.columns())
                    && cell.col() <= MAX_GRID_COLUMNS;
            if (!rowOk) {
                errors.add(path + ".row", "The row must be between 1 and the deck's number of rows.");
            }
            if (!colOk) {
                errors.add(path + ".col", "The column must be between 1 and the deck's number of columns.");
            }
            if (rowOk && colOk && !places.add(cell.row() * 100 + cell.col())) {
                errors.add(path, "Another cell is already at row " + cell.row() + ", column " + cell.col() + ".");
            }
            if (cell.type() == null) {
                errors.add(path + ".type", "Choose SEAT, DRIVER, DOOR, STAIRS, TOILET or LUGGAGE.");
                continue;
            }
            if (cell.type() != CellType.SEAT) {
                if (cell.number() != null) {
                    errors.add(path + ".number", "Only a seat has a number.");
                }
                if (cell.flags() != null) {
                    errors.add(path + ".flags", "Only a seat has flags.");
                }
                continue;
            }
            seats++;
            if (cell.number() == null || !SEAT_NUMBER.matcher(cell.number()).matches()) {
                errors.add(path + ".number", "The seat number is missing or invalid. Use 1 to 4 letters or digits.");
            } else if (!numbers.add(upper(cell.number()))) {
                errors.add(path + ".number", "Another seat already has number " + cell.number() + ".");
            }
            noDuplicates(cell.flags(), path + ".flags", errors);
        }
        return seats;
    }

    private static Set<String> gates(List<Gate> gates, Errors errors) {
        Set<String> codes = new HashSet<>();
        if (gates == null) {
            return codes;
        }
        if (gates.size() > MAX_GATES) {
            errors.add("gates", "A layout can have at most " + MAX_GATES + " gates.");
            return codes;
        }
        for (int i = 0; i < gates.size(); i++) {
            String path = "gates[" + i + "]";
            Gate gate = gates.get(i);
            if (gate == null) {
                errors.add(path, "A gate is required.");
                continue;
            }
            if (code(gate.code(), path + ".code", errors) && !codes.add(upper(gate.code()))) {
                errors.add(path + ".code", "Another gate already uses this code.");
            }
            name(gate.name(), path + ".name", errors);
            if (gate.position() != null) {
                point(gate.position(), path + ".position", errors);
            }
        }
        return codes;
    }

    private static void sections(List<Section> sections, Set<String> gateCodes, Errors errors) {
        if (sections == null || sections.isEmpty()) {
            errors.add("sections", "A layout needs at least one section.");
            return;
        }
        if (sections.size() > MAX_SECTIONS) {
            errors.add("sections", "A layout can have at most " + MAX_SECTIONS + " sections.");
            return;
        }
        Set<String> codes = new HashSet<>();
        long seats = 0;
        long capacity = 0;
        for (int i = 0; i < sections.size() && !errors.full(); i++) {
            String path = "sections[" + i + "]";
            Section section = sections.get(i);
            if (section == null) {
                errors.add(path, "A section is required.");
                continue;
            }
            if (code(section.code(), path + ".code", errors) && !codes.add(upper(section.code()))) {
                errors.add(path + ".code", "Another section already uses this code.");
            }
            name(section.name(), path + ".name", errors);
            if (section.group() != null) {
                name(section.group(), path + ".group", errors);
            }
            if (section.level() != null) {
                name(section.level(), path + ".level", errors);
            }
            rake(section, path, errors);
            shape(section.shape(), path + ".shape", errors);
            boolean capacityOk = false;
            if (section.capacity() == null) {
                errors.add(path + ".capacity", "The approved capacity is required.");
            } else if (section.capacity() < 1 || section.capacity() > MAX_SECTION_CAPACITY) {
                errors.add(path + ".capacity", "The approved capacity must be between 1 and " + MAX_SECTION_CAPACITY + ".");
            } else {
                capacityOk = true;
                capacity += section.capacity();
            }
            sectionGates(section.gates(), gateCodes, path + ".gates", errors);
            noDuplicates(section.flags(), path + ".flags", errors);
            if (section.type() == null) {
                errors.add(path + ".type", "Choose STANDING, SEATED or UNITS.");
                continue;
            }
            switch (section.type()) {
                case STANDING -> {
                    if (notEmpty(section.rows())) {
                        errors.add(path + ".rows", "A standing section has no rows.");
                    }
                    if (notEmpty(section.units())) {
                        errors.add(path + ".units", "A standing section has no units.");
                    }
                }
                case SEATED -> {
                    if (notEmpty(section.units())) {
                        errors.add(path + ".units", "A seated section has rows, not units.");
                    }
                    long sectionSeats = rows(section.rows(), path, errors);
                    seats += sectionSeats;
                    if (capacityOk && sectionSeats > section.capacity()) {
                        errors.add(path + ".capacity", "The section has " + sectionSeats
                                + " seats, more than its approved capacity of " + section.capacity() + ".");
                    }
                }
                case UNITS -> {
                    if (notEmpty(section.rows())) {
                        errors.add(path + ".rows", "A section of units has units, not rows.");
                    }
                    long held = units(section.units(), path, errors);
                    if (capacityOk && held > section.capacity()) {
                        errors.add(path + ".capacity", "Its units hold " + held
                                + " people, more than its approved capacity of " + section.capacity() + ".");
                    }
                }
            }
        }
        if (seats > MAX_SEATS) {
            errors.add("sections", "A layout can have at most " + MAX_SEATS + " seats; this one has " + seats + ".");
        }
        if (capacity > MAX_TOTAL_CAPACITY) {
            errors.add("sections", "The sections' capacities add up to " + capacity
                    + ", more than the " + MAX_TOTAL_CAPACITY + " a layout can hold.");
        }
    }

    /** Returns the section's seat count, counting only rows that are valid. */
    private static long rows(List<Row> rows, String sectionPath, Errors errors) {
        if (rows == null || rows.isEmpty()) {
            errors.add(sectionPath + ".rows", "A seated section needs at least one row.");
            return 0;
        }
        if (rows.size() > MAX_ROWS_PER_SECTION) {
            errors.add(sectionPath + ".rows", "A section can have at most " + MAX_ROWS_PER_SECTION + " rows.");
            return 0;
        }
        Set<String> labels = new HashSet<>();
        long seats = 0;
        for (int r = 0; r < rows.size() && !errors.full(); r++) {
            String path = sectionPath + ".rows[" + r + "]";
            Row row = rows.get(r);
            if (row == null) {
                errors.add(path, "A row is required.");
                continue;
            }
            if (row.label() == null || !ROW_LABEL.matcher(row.label()).matches()) {
                errors.add(path + ".label", "The row label is missing or invalid. " + ROW_RULE);
            } else if (!labels.add(upper(row.label()))) {
                errors.add(path + ".label", "Another row in this section already uses this label.");
            }
            seats += rowSeats(row, path, errors);
            boolean hasStart = row.start() != null;
            boolean hasEnd = row.end() != null;
            if (hasStart != hasEnd) {
                errors.add(path + (hasStart ? ".end" : ".start"), "Give both the first and the last seat's position, or neither.");
            }
            if (hasStart) {
                point(row.start(), path + ".start", errors);
            }
            if (hasEnd) {
                point(row.end(), path + ".end", errors);
            }
            if (row.via() != null) {
                if (!hasStart || !hasEnd) {
                    errors.add(path + ".via", "A curved row needs the first and the last seat's position too.");
                } else {
                    point(row.via(), path + ".via", errors);
                }
            }
        }
        return seats;
    }

    /** The row's seat count, or 0 when its numbering is not valid. */
    private static long rowSeats(Row row, String path, Errors errors) {
        Integer from = row.seatFrom();
        Integer to = row.seatTo();
        if (from == null || from < 1 || from > MAX_SEAT_NUMBER) {
            errors.add(path + ".seatFrom", "The first seat number must be between 1 and " + MAX_SEAT_NUMBER + ".");
            return 0;
        }
        if (to == null || to < from || to > MAX_SEAT_NUMBER) {
            errors.add(path + ".seatTo", "The last seat number must be between the first seat number and " + MAX_SEAT_NUMBER + ".");
            return 0;
        }
        Numbering numbering = row.numbering() == null ? Numbering.CONSECUTIVE : row.numbering();
        if (numbering != Numbering.CONSECUTIVE) {
            int parity = numbering == Numbering.ODD ? 1 : 0;
            String rule = numbering == Numbering.ODD ? "odd" : "even";
            if (from % 2 != parity) {
                errors.add(path + ".seatFrom", "The row is numbered with " + rule + " numbers only, so the first seat must be " + rule + ".");
                return 0;
            }
            if (to % 2 != parity) {
                errors.add(path + ".seatTo", "The row is numbered with " + rule + " numbers only, so the last seat must be " + rule + ".");
                return 0;
            }
        }
        int step = numbering == Numbering.CONSECUTIVE ? 1 : 2;
        int inRange = (to - from) / step + 1;
        if (inRange > MAX_SEATS_PER_ROW) {
            errors.add(path + ".seatTo", "A row can have at most " + MAX_SEATS_PER_ROW + " seats.");
            return 0;
        }
        Set<Integer> removed = new HashSet<>();
        if (row.removedSeats() != null) {
            for (int i = 0; i < row.removedSeats().size(); i++) {
                Integer seat = row.removedSeats().get(i);
                String seatPath = path + ".removedSeats[" + i + "]";
                if (!inRow(seat, from, to, step)) {
                    errors.add(seatPath, "Seat " + seat + " is not in this row.");
                } else if (!removed.add(seat)) {
                    errors.add(seatPath, "Seat " + seat + " is listed twice.");
                }
            }
        }
        if (removed.size() == inRange) {
            errors.add(path + ".removedSeats", "A row needs at least one seat.");
        }
        aisles(row.aisleAfter(), from, to, step, path, errors);
        if (row.seatFlags() != null) {
            for (Map.Entry<String, List<LayoutContent.SeatFlag>> entry : row.seatFlags().entrySet()) {
                String flagPath = path + ".seatFlags." + entry.getKey();
                Integer seat = seatNumber(entry.getKey());
                if (!inRow(seat, from, to, step) || removed.contains(seat)) {
                    errors.add(flagPath, "There is no seat " + entry.getKey() + " in this row.");
                    continue;
                }
                if (entry.getValue() == null || entry.getValue().isEmpty()) {
                    errors.add(flagPath, "List at least one flag, or leave the seat out.");
                    continue;
                }
                noDuplicates(entry.getValue(), flagPath, errors);
            }
        }
        return (long) inRange - removed.size();
    }

    /**
     * An aisle falls after a seat number of the row (a removed seat counts)
     * and before its last seat, each listed once (TIC-132).
     */
    private static void aisles(List<Integer> aisleAfter, int from, int to, int step, String path, Errors errors) {
        if (aisleAfter == null) {
            return;
        }
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < aisleAfter.size(); i++) {
            Integer seat = aisleAfter.get(i);
            String aislePath = path + ".aisleAfter[" + i + "]";
            if (!inRow(seat, from, to, step)) {
                errors.add(aislePath, "Seat " + seat + " is not in this row.");
            } else if (seat == to) {
                errors.add(aislePath, "An aisle falls between two seats: seat " + seat + " is the last in the row.");
            } else if (!seen.add(seat)) {
                errors.add(aislePath, "Seat " + seat + " is listed twice.");
            }
        }
    }

    /** Returns how many people the valid units hold. */
    private static long units(List<Unit> units, String sectionPath, Errors errors) {
        if (units == null || units.isEmpty()) {
            errors.add(sectionPath + ".units", "A section of units needs at least one unit.");
            return 0;
        }
        if (units.size() > MAX_UNITS_PER_SECTION) {
            errors.add(sectionPath + ".units", "A section can have at most " + MAX_UNITS_PER_SECTION + " units.");
            return 0;
        }
        Set<String> codes = new HashSet<>();
        long held = 0;
        for (int u = 0; u < units.size() && !errors.full(); u++) {
            String path = sectionPath + ".units[" + u + "]";
            Unit unit = units.get(u);
            if (unit == null) {
                errors.add(path, "A unit is required.");
                continue;
            }
            if (code(unit.code(), path + ".code", errors) && !codes.add(upper(unit.code()))) {
                errors.add(path + ".code", "Another unit in this section already uses this code.");
            }
            name(unit.label(), path + ".label", errors);
            if (unit.capacity() == null || unit.capacity() < 1 || unit.capacity() > MAX_UNIT_CAPACITY) {
                errors.add(path + ".capacity", "A unit holds between 1 and " + MAX_UNIT_CAPACITY + " people.");
            } else {
                held += unit.capacity();
            }
            if (unit.position() != null) {
                point(unit.position(), path + ".position", errors);
            }
            noDuplicates(unit.flags(), path + ".flags", errors);
        }
        return held;
    }

    private static void sectionGates(List<String> gates, Set<String> gateCodes, String path, Errors errors) {
        if (gates == null) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < gates.size(); i++) {
            String gate = gates.get(i);
            if (gate == null || !gateCodes.contains(upper(gate))) {
                errors.add(path + "[" + i + "]", "There is no gate " + gate + " in this layout.");
            } else if (!seen.add(upper(gate))) {
                errors.add(path + "[" + i + "]", "Gate " + gate + " is listed twice.");
            }
        }
    }

    private static void shape(List<Point> shape, String path, Errors errors) {
        if (shape == null || shape.size() < MIN_SHAPE_POINTS || shape.size() > MAX_SHAPE_POINTS) {
            errors.add(path, "A shape needs " + MIN_SHAPE_POINTS + " to " + MAX_SHAPE_POINTS + " points.");
            return;
        }
        for (int i = 0; i < shape.size(); i++) {
            if (!point(shape.get(i), path + "[" + i + "]", errors)) {
                return;
            }
        }
    }

    /** A point inside the map: x and y from 0 to 1. */
    private static boolean point(Point point, String path, Errors errors) {
        if (point == null || !fraction(point.x()) || !fraction(point.y())) {
            errors.add(path, "A point needs x and y between 0 and 1.");
            return false;
        }
        return true;
    }

    private static boolean fraction(Double value) {
        return value != null && !value.isNaN() && value >= 0 && value <= 1;
    }

    private static boolean code(String code, String path, Errors errors) {
        if (code == null || !CODE.matcher(code).matches()) {
            errors.add(path, "The code is missing or invalid. " + CODE_RULE);
            return false;
        }
        return true;
    }

    private static void name(String name, String path, Errors errors) {
        if (name == null || name.isBlank()) {
            errors.add(path, "A name is required.");
        } else if (name.length() > MAX_NAME_LENGTH) {
            errors.add(path, "Use at most " + MAX_NAME_LENGTH + " characters.");
        }
    }

    private static <T> void noDuplicates(List<T> values, String path, Errors errors) {
        if (values == null) {
            return;
        }
        Set<T> seen = new HashSet<>();
        for (T value : values) {
            if (value == null) {
                errors.add(path, "A flag is not recognised.");
                return;
            }
            if (!seen.add(value)) {
                errors.add(path, "Flag " + value + " is listed twice.");
                return;
            }
        }
    }

    private static boolean inRow(Integer seat, int from, int to, int step) {
        return seat != null && seat >= from && seat <= to && (seat - from) % step == 0;
    }

    private static Integer seatNumber(String key) {
        if (key == null || key.isEmpty() || key.length() > 4 || !key.chars().allMatch(Character::isDigit)) {
            return null;
        }
        int number = Integer.parseInt(key);
        // "012" is not how seat 12 is written: one spelling per seat.
        return String.valueOf(number).equals(key) ? number : null;
    }

    private static boolean notEmpty(List<?> list) {
        return list != null && !list.isEmpty();
    }

    private static String upper(String code) {
        return code.toUpperCase(Locale.ROOT);
    }

    /** Collected problems; the first one per path wins, and at most {@link #MAX_ERRORS} are kept. */
    private static final class Errors {
        final Map<String, String> map = new LinkedHashMap<>();
        private boolean truncated;

        void add(String path, String message) {
            if (map.size() >= MAX_ERRORS) {
                if (!truncated) {
                    truncated = true;
                    map.put("content", "There are more problems. Fix these and save again to see the rest.");
                }
                return;
            }
            map.putIfAbsent(path, message);
        }

        boolean full() {
            return truncated;
        }
    }
}
