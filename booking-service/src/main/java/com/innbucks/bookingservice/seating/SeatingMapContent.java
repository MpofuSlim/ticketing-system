package com.innbucks.bookingservice.seating;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * booking-service's copy of a seating layout's map document, as event-service
 * serves an approved version (TIC-1, {@code LayoutContent} there).
 *
 * <p>Only what selling needs: sections, rows, units, the CREW flag, the
 * gates that serve each section (printed on the ticket), and the aisles in a
 * row (TIC-132), which decide which seats are next to each other, and a
 * vehicle's decks of grid cells (TIC-74). Enum
 * values are read as text, so a section type or flag a later event-service
 * adds never makes the map unreadable here; {@link SeatingMap} decides what a
 * value means and refuses a section type it does not know. Services share no
 * code, so a change to the map document is made in both places.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SeatingMapContent(Integer schemaVersion, List<Gate> gates, List<Section> sections, Vehicle vehicle) {

    public SeatingMapContent(Integer schemaVersion, List<Gate> gates, List<Section> sections) {
        this(schemaVersion, gates, sections, null);
    }

    public SeatingMapContent(Integer schemaVersion, List<Section> sections) {
        this(schemaVersion, null, sections, null);
    }

    /** A vehicle's seats (TIC-74): one deck {@code L}, or {@code L} and {@code U}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Vehicle(String type, List<Deck> decks) { }

    /** A deck's grid: row 1 is the front, column 1 the driver's side; a cell not listed is the aisle. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Deck(String code, String name, Integer rows, Integer columns, List<Cell> cells) { }

    /** A grid cell; only a SEAT is sold, by its {@code number} as the operator typed it. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Cell(Integer row, Integer col, String type, String number, List<String> flags) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Gate(String code, String name) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Section(String code, String name, String type, Integer capacity,
                          List<Row> rows, List<Unit> units, List<String> gates,
                          // The stand (TIC-132) and the tier (TIC-139): labels, printed on the ticket.
                          String group, String level,
                          // The outline on the map (TIC-141: a standing zone must lie inside it).
                          List<Point> shape) {

        public Section(String code, String name, String type, Integer capacity, List<Row> rows, List<Unit> units) {
            this(code, name, type, capacity, rows, units, null, null, null, null);
        }

        public Section(String code, String name, String type, Integer capacity, List<Row> rows, List<Unit> units,
                       List<String> gates) {
            this(code, name, type, capacity, rows, units, gates, null, null, null);
        }

        public Section(String code, String name, String type, Integer capacity, List<Row> rows, List<Unit> units,
                       List<String> gates, String group, String level) {
            this(code, name, type, capacity, rows, units, gates, group, level, null);
        }
    }

    /** A point on the map: fractions of the image, 0 to 1 from the top left. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Point(Double x, Double y) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Row(String label, Integer seatFrom, Integer seatTo, String numbering,
                      List<Integer> removedSeats, Map<String, List<String>> seatFlags, List<Integer> aisleAfter) {

        public Row(String label, Integer seatFrom, Integer seatTo, String numbering,
                   List<Integer> removedSeats, Map<String, List<String>> seatFlags) {
            this(label, seatFrom, seatTo, numbering, removedSeats, seatFlags, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Unit(String code, String label, Integer capacity, List<String> flags) { }
}
