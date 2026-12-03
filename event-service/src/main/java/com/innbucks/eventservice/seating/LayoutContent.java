package com.innbucks.eventservice.seating;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * What a seating layout version holds (TIC-1): its gates and its sections, as
 * one JSON document stored in {@code seating_layout_versions.content}.
 *
 * <p>Coordinates are fractions of the map image, 0 to 1 from the top left, so a
 * map can be drawn at any size. A seated section lists its rows compactly (a
 * label, a first and last seat, a numbering rule, the seats taken out) rather
 * than every seat: a 60,000-seat stadium is a few thousand rows, not 60,000
 * objects. Every seat still has a stable key, {@link SeatKeys}. A row may be
 * split by aisles ({@code aisleAfter}), and a section may name the stand it is
 * in ({@code group}); neither changes a seat's key (TIC-132).
 *
 * <p>A venue layout may also hold {@code features} (TIC-138): what is inside
 * the venue but never sold, such as the pitch, the stage or the toilets, so a
 * map looks like the venue. A section may name its tier ({@code level},
 * TIC-139), and a row may curve through a third point ({@code via}, TIC-140).
 * None of them changes what is sold or a seat's key.
 *
 * <p>For clients that draw the venue in 3D (TIC-144), a venue layout may say
 * how many metres its width covers ({@code scale}), a section how high it
 * starts and how much each row rises ({@code rake}), and a feature how tall it
 * is and how high it starts ({@code heightMetres}, {@code baseMetres}). They
 * are figures the organiser types: drawn only, never read by a sale.
 *
 * <p>A VEHICLE layout (TIC-74) holds a {@link Vehicle} instead: one or two
 * decks, each a grid of cells. It has no gates, sections or features, and a
 * venue layout has no vehicle.
 *
 * <p>Records hold exactly what the client sent; {@link LayoutValidator} decides
 * whether it is a layout. Unknown properties are refused by the codec, so a
 * misspelt field is an error rather than silently dropped.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LayoutContent(
        Integer schemaVersion,
        List<Gate> gates,
        List<Section> sections,
        // VEHICLE layouts only (TIC-74).
        Vehicle vehicle,
        // Venue layouts only (TIC-138): drawn, never sold.
        List<Feature> features,
        // Venue layouts only (TIC-144): the real size, for 3D.
        Scale scale) {

    /** The document shape this build writes. */
    public static final int SCHEMA_VERSION = 1;

    /** A venue layout (the shape before TIC-74). */
    public LayoutContent(Integer schemaVersion, List<Gate> gates, List<Section> sections) {
        this(schemaVersion, gates, sections, null, null);
    }

    /** A layout with no features (the shape before TIC-138). */
    public LayoutContent(Integer schemaVersion, List<Gate> gates, List<Section> sections, Vehicle vehicle) {
        this(schemaVersion, gates, sections, vehicle, null, null);
    }

    /** A layout with no scale (the shape before TIC-144). */
    public LayoutContent(Integer schemaVersion, List<Gate> gates, List<Section> sections, Vehicle vehicle,
                         List<Feature> features) {
        this(schemaVersion, gates, sections, vehicle, features, null);
    }

    /** How many metres the map's full width (x from 0 to 1) covers; height follows from the image (TIC-144). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Scale(Double widthMetres) { }

    /**
     * How a section rises (TIC-144): its front row's height above the ground,
     * and how much each row rises above the one in front. A standing section
     * has no rows, so only the first. Left out = flat on the ground.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Rake(Double frontHeightMetres, Double rowRiseMetres) { }

    /**
     * What a feature is (TIC-138). Each app draws a type in its own style, so
     * a pitch looks like a pitch in light and dark. A fixed list: a new type is
     * a backend change deployed before the portal uses it, and an app draws a
     * type it does not know as {@link #OTHER}. Entrances are the layout's gates.
     */
    public enum FeatureType {
        // Field of play.
        PITCH, TRACK, COURT, RING,
        // Performance.
        STAGE, SCREEN, SOUND_DESK, DANCE_FLOOR,
        // Getting around.
        EXIT, WALKWAY, STAIRS, BARRIER,
        // Amenities.
        BAR, FOOD, TOILETS, FIRST_AID, MERCHANDISE, PARKING,
        // Text on the map, at a point.
        LABEL,
        OTHER
    }

    /**
     * Something inside the venue that is never sold (TIC-138): no code, no
     * capacity, never in a seating plan, availability or a ticket. A
     * {@code LABEL} is a name at a point ({@code at}); every other type is an
     * outline ({@code shape}). Clients draw features first, then sections,
     * then the features marked {@code above}.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Feature(FeatureType type, String name, List<Point> shape, Point at, Boolean above,
                          // Optional (TIC-144): how tall it is, and how far above the ground it starts. Not on a LABEL.
                          Double heightMetres, Double baseMetres) {

        /** A feature with no heights (the shape before TIC-144). */
        public Feature(FeatureType type, String name, List<Point> shape, Point at, Boolean above) {
            this(type, name, shape, at, above, null, null);
        }
    }

    /** What the vehicle is called; a label only. */
    public enum VehicleType { BUS, MINIBUS, COACH }

    /** What fills a grid cell. Only a SEAT is sold; a cell not listed is the aisle. */
    public enum CellType { SEAT, DRIVER, DOOR, STAIRS, TOILET, LUGGAGE }

    /**
     * A vehicle's seats (TIC-74): one deck ({@code L}) or two ({@code L} and
     * {@code U}). Seat numbers run through the whole vehicle.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Vehicle(VehicleType type, List<Deck> decks) { }

    /**
     * One deck: a grid of {@code rows} by {@code columns}. Row 1 is the front,
     * column 1 the driver's side.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Deck(String code, String name, Integer rows, Integer columns, List<Cell> cells) { }

    /**
     * A grid cell. {@code number} is the seat number the operator typed, printed
     * on the ticket exactly so; {@code number} and {@code flags} are for a SEAT only.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Cell(Integer row, Integer col, CellType type, String number, List<SeatFlag> flags) { }

    public enum SectionType {
        /** A capacity, no seats: a terrace, a dance floor, a field. */
        STANDING,
        /** Rows of numbered seats. */
        SEATED,
        /** Units sold whole: a table, a box, a berth. */
        UNITS
    }

    public enum SectionFlag { ACCESSIBLE, FAMILY, AWAY_END, RESTRICTED_VIEW }

    /** {@code CREW} is for vehicles (TIC-74): a seat never sold. */
    public enum SeatFlag { ACCESSIBLE, PRIORITY, RESTRICTED_VIEW, CREW }

    /**
     * How the seats of a row are numbered between {@code seatFrom} and
     * {@code seatTo}. Theatres often number one side odd and the other even.
     */
    public enum Numbering { CONSECUTIVE, ODD, EVEN }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Point(Double x, Double y) { }

    /** A gate or door, where people come in. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Gate(String code, String name, Point position) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Section(
            String code,
            String name,
            // Optional: what the section belongs to, e.g. a stand ("East Stand"), for clients to group by (TIC-132).
            String group,
            // Optional: the tier, e.g. "Lower", "Upper", "Balcony" (TIC-139). A label, like group.
            String level,
            SectionType type,
            // The outline on the map: 3 to 200 points.
            List<Point> shape,
            // The approved (licensed) capacity. Seats and units never add up to more.
            Integer capacity,
            // Codes of the gates that serve it.
            List<String> gates,
            List<SectionFlag> flags,
            // SEATED only.
            List<Row> rows,
            // UNITS only.
            List<Unit> units,
            // Optional (TIC-144): how the section rises, for 3D.
            Rake rake) {

        /** A section with no rake (the shape before TIC-144). */
        public Section(String code, String name, String group, String level, SectionType type, List<Point> shape,
                       Integer capacity, List<String> gates, List<SectionFlag> flags, List<Row> rows,
                       List<Unit> units) {
            this(code, name, group, level, type, shape, capacity, gates, flags, rows, units, null);
        }

        /** A section with no group (the shape before TIC-132). */
        public Section(String code, String name, SectionType type, List<Point> shape, Integer capacity,
                       List<String> gates, List<SectionFlag> flags, List<Row> rows, List<Unit> units) {
            this(code, name, null, null, type, shape, capacity, gates, flags, rows, units, null);
        }

        /** A section with no level (the shape before TIC-139). */
        public Section(String code, String name, String group, SectionType type, List<Point> shape,
                       Integer capacity, List<String> gates, List<SectionFlag> flags, List<Row> rows,
                       List<Unit> units) {
            this(code, name, group, null, type, shape, capacity, gates, flags, rows, units, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Row(
            String label,
            Integer seatFrom,
            Integer seatTo,
            // Absent = CONSECUTIVE.
            Numbering numbering,
            // Seat numbers in the range that do not exist (a pillar, a camera position).
            List<Integer> removedSeats,
            // Seat number (as text, a JSON object key) to its flags.
            Map<String, List<SeatFlag>> seatFlags,
            // Seat numbers after which an aisle falls (TIC-132): the seats either side are not next to each other.
            List<Integer> aisleAfter,
            // Where the first and last seat are drawn; the seats between are spaced evenly.
            Point start,
            Point end,
            // Optional (TIC-140): a point the row passes through between start and end, so clients draw an arc.
            Point via) {

        /** A row with no aisle (the shape before TIC-132). */
        public Row(String label, Integer seatFrom, Integer seatTo, Numbering numbering, List<Integer> removedSeats,
                   Map<String, List<SeatFlag>> seatFlags, Point start, Point end) {
            this(label, seatFrom, seatTo, numbering, removedSeats, seatFlags, null, start, end, null);
        }

        /** A straight row (the shape before TIC-140). */
        public Row(String label, Integer seatFrom, Integer seatTo, Numbering numbering, List<Integer> removedSeats,
                   Map<String, List<SeatFlag>> seatFlags, List<Integer> aisleAfter, Point start, Point end) {
            this(label, seatFrom, seatTo, numbering, removedSeats, seatFlags, aisleAfter, start, end, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Unit(
            String code,
            String label,
            // How many people it holds. It is sold whole, whatever that number.
            Integer capacity,
            Point position,
            List<SeatFlag> flags) { }
}
