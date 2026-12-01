package com.innbucks.bookingservice.seating;

import java.util.ArrayList;
import java.util.Collections;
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
 */
public final class SeatingMap {

    public static final char SEPARATOR = ':';
    static final String CREW = "CREW";

    public enum SectionType { STANDING, SEATED, UNITS }

    private final UUID versionId;
    private final Map<String, Section> sections;

    private SeatingMap(UUID versionId, Map<String, Section> sections) {
        this.versionId = versionId;
        this.sections = sections;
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

    static String upper(String s) {
        return s.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Indexes an approved map. event-service validated it before approving it,
     * so this only guards against what a later event-service could add: a
     * section type this build does not know is refused.
     */
    public static SeatingMap of(UUID versionId, SeatingMapContent content) {
        Map<String, Section> sections = new LinkedHashMap<>();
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
                sections.put(upper(s.code()), Section.of(s, type));
            }
        }
        return new SeatingMap(versionId, Collections.unmodifiableMap(sections));
    }

    /** A map this build can't sell on (a section type it does not know). */
    public static class UnreadableMapException extends RuntimeException {
        public UnreadableMapException(String message) {
            super(message);
        }
    }

    public record Section(String code, SectionType type, int capacity,
                          Map<String, Row> rows, Map<String, Unit> units) {

        static Section of(SeatingMapContent.Section s, SectionType type) {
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
            return new Section(s.code(), type, s.capacity() == null ? 0 : s.capacity(),
                    Collections.unmodifiableMap(rows), Collections.unmodifiableMap(units));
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

    public record Row(String label, List<Integer> numbers, Set<Integer> crew) {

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
            return new Row(r.label(), List.copyOf(numbers), Set.copyOf(crew));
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
}
