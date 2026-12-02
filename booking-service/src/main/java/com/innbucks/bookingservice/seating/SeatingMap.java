package com.innbucks.bookingservice.seating;

import java.util.ArrayList;
import com.innbucks.bookingservice.dto.SeatingGateDTO;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * An approved seating map, indexed for seating plans (TIC-6). Immutable, so
 * one copy can be cached and shared: an approved version never changes.
 *
 * <p>Codes and row labels are looked up in any letter case (they are unique
 * case-insensitively on the map) and always given back as the map spells
 * them, so a key built here matches the key event-service builds:
 * {@code N1:A:12} for a seat, {@code VIP:T4} for a unit.
 *
 * <p>A seat or unit flagged {@code CREW} is never sold, so it is left out of
 * every list of places here and only answered by {@link Row#isCrew} /
 * {@link Unit#crew()}.
 *
 * <p>A vehicle (TIC-74) is one {@link SectionType#DECK} section per deck
 * ({@code L}, and {@code U} on a two-deck vehicle). Its seats are keyed
 * {@code L:12}, the number as the operator typed it, and know their grid row
 * and column; two seats are next to each other only in one grid row, in
 * neighbouring columns.
 */
public final class SeatingMap {

    public static final char SEPARATOR = ':';
    static final String CREW = "CREW";

    public enum SectionType { STANDING, SEATED, UNITS, DECK }

    static final String SEAT_CELL = "SEAT";
    static final String UPPER_DECK = "U";

    private final UUID versionId;
    private final Map<String, Section> sections;
    /** How many decks the vehicle has; 0 on a venue map. */
    private final int decks;
    /** Each venue section's outline, by upper-cased code (TIC-141). */
    private final Map<String, List<SeatingMapContent.Point>> outlines;

    private SeatingMap(UUID versionId, Map<String, Section> sections, int decks,
                       Map<String, List<SeatingMapContent.Point>> outlines) {
        this.versionId = versionId;
        this.sections = sections;
        this.decks = decks;
        this.outlines = outlines;
    }

    /** The outline of the section with this code; empty when the map has none (a deck, an older map). */
    public List<SeatingMapContent.Point> outlineOf(String sectionCode) {
        return sectionCode == null ? List.of() : outlines.getOrDefault(upper(sectionCode), List.of());
    }

    /** A vehicle's map (TIC-74). */
    public boolean isVehicle() {
        return decks > 0;
    }

    /**
     * Where a ticket sits, as it is printed, on a vehicle (TIC-74): "Seat 12",
     * or "Upper deck, Seat 12" on a two-deck vehicle; "Any seat" ("Upper deck,
     * any seat") when sold by count. On a venue map, the place with the
     * section's stand and tier in front, or null when it names neither.
     */
    public String placeLabel(String sectionCode, String placeKey) {
        if (!isVehicle()) {
            return venueLabel(sectionCode, placeKey);
        }
        String deck = decks > 1 ? (UPPER_DECK.equalsIgnoreCase(sectionCode) ? "Upper deck" : "Lower deck") : null;
        if (placeKey == null) {
            return deck == null ? "Any seat" : deck + ", any seat";
        }
        String[] parts = placeKey.split(":", -1);
        String seat = "Seat " + (parts.length == 2 ? parts[1] : placeKey);
        return deck == null ? seat : deck + ", " + seat;
    }

    /** The longest label kept on a ticket ({@code booking_items.seat_label}, V47). */
    static final int MAX_LABEL = 400;

    /**
     * A venue ticket's place with its stand and tier in front (TIC-139):
     * "East Stand, Upper, Section N1, Row A, Seat 12", "East Stand, Section VIP,
     * T4", "Upper, Section GA". Null when the section names neither, so the
     * ticket prints its place from the key exactly as before.
     */
    private String venueLabel(String sectionCode, String placeKey) {
        Section section = section(sectionCode);
        if (section == null || section.where() == null) {
            return null;
        }
        String place;
        String[] parts = placeKey == null ? new String[0] : placeKey.split(":", -1);
        if (placeKey == null) {
            place = "Section " + section.code();
        } else if (parts.length == 3) {
            place = "Section " + parts[0] + ", Row " + parts[1] + ", Seat " + parts[2];
        } else if (parts.length == 2) {
            place = "Section " + parts[0] + ", " + parts[1];
        } else {
            place = "Section " + section.code() + ", " + placeKey;
        }
        String label = section.where() + ", " + place;
        return label.length() > MAX_LABEL ? null : label;
    }

    public UUID versionId() {
        return versionId;
    }

    /** The section with this code, in any letter case; null when none. */
    public Section section(String code) {
        return code == null ? null : sections.get(upper(code));
    }

    public List<Section> sections() {
        return List.copyOf(sections.values());
    }

    public static String seatKey(String sectionCode, String rowLabel, int number) {
        return sectionCode + SEPARATOR + rowLabel + SEPARATOR + number;
    }

    public static String unitKey(String sectionCode, String unitCode) {
        return sectionCode + SEPARATOR + unitCode;
    }

    /** A vehicle seat (TIC-74): {@code L:12}. */
    public static String deckSeatKey(String deckCode, String number) {
        return deckCode + SEPARATOR + number;
    }

    static String upper(String s) {
        return s.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Indexes an approved map. event-service validated it before approving it,
     * so this only guards against what a later event-service could add: a
     * section type this build does not know is refused.
     */
    public static SeatingMap of(UUID versionId, SeatingMapContent content) {
        Map<String, String> gateNames = new HashMap<>();
        if (content != null && content.gates() != null) {
            for (SeatingMapContent.Gate g : content.gates()) {
                if (g != null && g.code() != null) {
                    gateNames.put(upper(g.code()), g.name());
                }
            }
        }
        Map<String, Section> sections = new LinkedHashMap<>();
        Map<String, List<SeatingMapContent.Point>> outlines = new HashMap<>();
        int decks = 0;
        if (content != null && content.vehicle() != null && content.vehicle().decks() != null) {
            for (SeatingMapContent.Deck d : content.vehicle().decks()) {
                if (d != null && d.code() != null) {
                    sections.put(upper(d.code()), Section.ofDeck(d));
                    decks++;
                }
            }
        }
        if (content != null && content.sections() != null) {
            for (SeatingMapContent.Section s : content.sections()) {
                if (s == null || s.code() == null) {
                    continue;
                }
                SectionType type;
                try {
                    type = SectionType.valueOf(s.type() == null ? "" : s.type());
                } catch (IllegalArgumentException e) {
                    throw new UnreadableMapException("Section " + s.code() + " has a type this build can't sell: "
                            + s.type());
                }
                sections.put(upper(s.code()), Section.of(s, type, gateNames));
                if (s.shape() != null && s.shape().stream().allMatch(SeatingMap::onMap)) {
                    outlines.put(upper(s.code()), List.copyOf(s.shape()));
                }
            }
        }
        return new SeatingMap(versionId, Collections.unmodifiableMap(sections), decks,
                Collections.unmodifiableMap(outlines));
    }

    static boolean onMap(SeatingMapContent.Point p) {
        return p != null && fraction(p.x()) && fraction(p.y());
    }

    private static boolean fraction(Double v) {
        return v != null && !v.isNaN() && v >= 0 && v <= 1;
    }

    /** A map this build can't sell on (a section type it does not know). */
    public static class UnreadableMapException extends RuntimeException {
        public UnreadableMapException(String message) {
            super(message);
        }
    }

    /**
     * The gates that serve the section with this code, as the map names them
     * (TIC-43): what a ticket sold there prints. Empty when the section is
     * unknown or lists none.
     */
    public List<SeatingGateDTO> gatesOf(String sectionCode) {
        Section section = section(sectionCode);
        return section == null ? List.of() : section.gates();
    }

    /**
     * A map section. {@code seats} is a DECK's seats (TIC-74), by upper-cased
     * number, front to back and left to right; empty on every other section.
     */
    public record Section(String code, SectionType type, int capacity,
                          Map<String, Row> rows, Map<String, Unit> units, List<SeatingGateDTO> gates,
                          Map<String, DeckSeat> seats,
                          // "East Stand, Upper": the stand and the tier, as printed before the place; null when neither.
                          String where) {

        public Section(String code, SectionType type, int capacity, Map<String, Row> rows,
                       Map<String, Unit> units, List<SeatingGateDTO> gates) {
            this(code, type, capacity, rows, units, gates, Map.of(), null);
        }

        public Section(String code, SectionType type, int capacity, Map<String, Row> rows,
                       Map<String, Unit> units, List<SeatingGateDTO> gates, Map<String, DeckSeat> seats) {
            this(code, type, capacity, rows, units, gates, seats, null);
        }

        /** A deck: its seats in grid order. Its capacity is the seats that can be sold (not crew). */
        static Section ofDeck(SeatingMapContent.Deck d) {
            List<DeckSeat> seats = new ArrayList<>();
            if (d.cells() != null) {
                for (SeatingMapContent.Cell c : d.cells()) {
                    if (c != null && SEAT_CELL.equals(c.type()) && c.number() != null && c.row() != null
                            && c.col() != null) {
                        seats.add(new DeckSeat(c.number(), c.row(), c.col(),
                                c.flags() != null && c.flags().contains(CREW)));
                    }
                }
            }
            seats.sort(java.util.Comparator.comparingInt(DeckSeat::row).thenComparingInt(DeckSeat::col));
            Map<String, DeckSeat> byNumber = new LinkedHashMap<>();
            for (DeckSeat seat : seats) {
                byNumber.putIfAbsent(upper(seat.number()), seat);
            }
            int sellable = (int) byNumber.values().stream().filter(seat -> !seat.crew()).count();
            return new Section(d.code(), SectionType.DECK, sellable, Map.of(), Map.of(), List.of(),
                    Collections.unmodifiableMap(byNumber));
        }

        /** A deck's seat by its number, in any letter case; null when none. */
        public DeckSeat deckSeat(String number) {
            return number == null ? null : seats.get(upper(number));
        }

        /** Every seat key a deck sells (crew left out), in grid order. */
        public List<String> sellableDeckKeys() {
            List<String> keys = new ArrayList<>();
            for (DeckSeat seat : seats.values()) {
                if (!seat.crew()) {
                    keys.add(deckSeatKey(code, seat.number()));
                }
            }
            return keys;
        }

        static Section of(SeatingMapContent.Section s, SectionType type, Map<String, String> gateNames) {
            Map<String, Row> rows = new LinkedHashMap<>();
            if (type == SectionType.SEATED && s.rows() != null) {
                for (SeatingMapContent.Row r : s.rows()) {
                    if (r != null && r.label() != null && r.seatFrom() != null && r.seatTo() != null) {
                        rows.put(upper(r.label()), Row.of(r));
                    }
                }
            }
            Map<String, Unit> units = new LinkedHashMap<>();
            if (type == SectionType.UNITS && s.units() != null) {
                for (SeatingMapContent.Unit u : s.units()) {
                    if (u != null && u.code() != null) {
                        units.put(upper(u.code()), new Unit(u.code(), u.capacity() == null ? 0 : u.capacity(),
                                u.flags() != null && u.flags().contains(CREW)));
                    }
                }
            }
            // A gate code the map's gate list does not name keeps its code alone:
            // event-service refuses one, so this only guards an older map.
            List<SeatingGateDTO> gates = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            if (s.gates() != null) {
                for (String code : s.gates()) {
                    if (code != null && !code.isBlank() && seen.add(upper(code))) {
                        gates.add(new SeatingGateDTO(code.trim(), gateNames.get(upper(code))));
                    }
                }
            }
            return new Section(s.code(), type, s.capacity() == null ? 0 : s.capacity(),
                    Collections.unmodifiableMap(rows), Collections.unmodifiableMap(units), List.copyOf(gates),
                    Map.of(), where(s.group(), s.level()));
        }

        /** "East Stand, Upper", "East Stand", "Upper" or null: one line, as typed. */
        static String where(String group, String level) {
            List<String> parts = new ArrayList<>();
            for (String part : new String[] {group, level}) {
                if (part != null && !part.isBlank()) {
                    parts.add(part.strip().replaceAll("\\s+", " "));
                }
            }
            return parts.isEmpty() ? null : String.join(", ", parts);
        }

        public Row row(String label) {
            return label == null ? null : rows.get(upper(label));
        }

        public Unit unit(String unitCode) {
            return unitCode == null ? null : units.get(upper(unitCode));
        }

        /** Every seat key a seated section sells (crew left out), row by row. */
        public List<String> sellableSeatKeys() {
            List<String> keys = new ArrayList<>();
            for (Row row : rows.values()) {
                row.addSellableKeys(code, keys);
            }
            return keys;
        }

        /** Every unit key a units section sells (crew left out). */
        public List<String> sellableUnitKeys() {
            List<String> keys = new ArrayList<>();
            for (Unit unit : units.values()) {
                if (!unit.crew()) {
                    keys.add(unitKey(code, unit.code()));
                }
            }
            return keys;
        }
    }

    /**
     * A seated row. {@code aisles} are the seat numbers after which an aisle
     * falls (TIC-132): two seats are next to each other only when no aisle
     * lies between them.
     */
    public record Row(String label, List<Integer> numbers, Set<Integer> crew, List<Integer> aisles) {

        public Row(String label, List<Integer> numbers, Set<Integer> crew) {
            this(label, numbers, crew, List.of());
        }

        static Row of(SeatingMapContent.Row r) {
            String numbering = r.numbering() == null ? "CONSECUTIVE" : r.numbering();
            int step = "CONSECUTIVE".equals(numbering) ? 1 : 2;
            Set<Integer> removed = r.removedSeats() == null ? Set.of() : new HashSet<>(r.removedSeats());
            List<Integer> numbers = new ArrayList<>();
            for (int n = r.seatFrom(); n <= r.seatTo(); n += step) {
                if (!removed.contains(n)) {
                    numbers.add(n);
                }
            }
            Set<Integer> crew = new HashSet<>();
            if (r.seatFlags() != null) {
                r.seatFlags().forEach((seat, flags) -> {
                    if (flags != null && flags.contains(CREW)) {
                        try {
                            crew.add(Integer.parseInt(seat.trim()));
                        } catch (NumberFormatException ignored) {
                            // event-service refuses a flag on something that is not a seat number.
                        }
                    }
                });
            }
            List<Integer> aisles = r.aisleAfter() == null ? List.of()
                    : r.aisleAfter().stream().filter(java.util.Objects::nonNull).distinct().sorted().toList();
            return new Row(r.label(), List.copyOf(numbers), Set.copyOf(crew), aisles);
        }

        /**
         * True when an aisle lies between seats {@code a} and {@code b}: an
         * aisle after seat x separates every pair with one seat at or before
         * x and the other after it, whether or not seat x itself exists.
         */
        public boolean aisleBetween(int a, int b) {
            int low = Math.min(a, b);
            int high = Math.max(a, b);
            for (int x : aisles) {
                if (x >= low && x < high) {
                    return true;
                }
            }
            return false;
        }

        public boolean has(int number) {
            return Collections.binarySearch(numbers, number) >= 0;
        }

        public boolean isCrew(int number) {
            return crew.contains(number);
        }

        void addSellableKeys(String sectionCode, List<String> keys) {
            for (int n : numbers) {
                if (!crew.contains(n)) {
                    keys.add(seatKey(sectionCode, label, n));
                }
            }
        }
    }

    public record Unit(String code, int capacity, boolean crew) { }

    /** A vehicle seat (TIC-74): its number as typed, and its place in the deck's grid. */
    public record DeckSeat(String number, int row, int col, boolean crew) { }
}
