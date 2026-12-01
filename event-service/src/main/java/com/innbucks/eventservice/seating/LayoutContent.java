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
 * <p>Records hold exactly what the client sent; {@link LayoutValidator} decides
 * whether it is a layout. Unknown properties are refused by the codec, so a
 * misspelt field is an error rather than silently dropped.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LayoutContent(
        Integer schemaVersion,
        List<Gate> gates,
        List<Section> sections) {

    /** The document shape this build writes. */
    public static final int SCHEMA_VERSION = 1;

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
            List<Unit> units) {

        /** A section with no group (the shape before TIC-132). */
        public Section(String code, String name, SectionType type, List<Point> shape, Integer capacity,
                       List<String> gates, List<SectionFlag> flags, List<Row> rows, List<Unit> units) {
            this(code, name, null, type, shape, capacity, gates, flags, rows, units);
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
            Point end) {

        /** A row with no aisle (the shape before TIC-132). */
        public Row(String label, Integer seatFrom, Integer seatTo, Numbering numbering, List<Integer> removedSeats,
                   Map<String, List<SeatFlag>> seatFlags, Point start, Point end) {
            this(label, seatFrom, seatTo, numbering, removedSeats, seatFlags, null, start, end);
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
