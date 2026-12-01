package com.innbucks.bookingservice.seating;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * booking-service's copy of a seating layout's map document, as event-service
 * serves an approved version (TIC-1, {@code LayoutContent} there).
 *
 * <p>Only what selling needs: sections, rows, units and the CREW flag. Enum
 * values are read as text, so a section type or flag a later event-service
 * adds never makes the map unreadable here; {@link SeatingMap} decides what a
 * value means and refuses a section type it does not know. Services share no
 * code, so a change to the map document is made in both places.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SeatingMapContent(Integer schemaVersion, List<Section> sections) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Section(String code, String name, String type, Integer capacity,
                          List<Row> rows, List<Unit> units) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Row(String label, Integer seatFrom, Integer seatTo, String numbering,
                      List<Integer> removedSeats, Map<String, List<String>> seatFlags) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Unit(String code, String label, Integer capacity, List<String> flags) { }
}
