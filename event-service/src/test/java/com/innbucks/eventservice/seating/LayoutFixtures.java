package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.seating.LayoutContent.Gate;
import com.innbucks.eventservice.seating.LayoutContent.Numbering;
import com.innbucks.eventservice.seating.LayoutContent.Point;
import com.innbucks.eventservice.seating.LayoutContent.Row;
import com.innbucks.eventservice.seating.LayoutContent.SeatFlag;
import com.innbucks.eventservice.seating.LayoutContent.Section;
import com.innbucks.eventservice.seating.LayoutContent.SectionFlag;
import com.innbucks.eventservice.seating.LayoutContent.SectionType;
import com.innbucks.eventservice.seating.LayoutContent.Unit;

import java.util.List;
import java.util.Map;

/**
 * A small valid venue: a seated stand, a standing terrace and a row of hospitality tables.
 * And a small valid bus ({@link #bus()}).
 */
public final class LayoutFixtures {

    private LayoutFixtures() {
    }

    public static List<Point> square() {
        return List.of(new Point(0.1, 0.1), new Point(0.4, 0.1), new Point(0.4, 0.3), new Point(0.1, 0.3));
    }

    public static Row row(String label, int from, int to) {
        return new Row(label, from, to, null, null, null, null, null);
    }

    public static Section seated(String code, int capacity, List<Row> rows) {
        return new Section(code, "Stand " + code, SectionType.SEATED, square(), capacity, List.of("G1"),
                null, rows, null);
    }

    public static LayoutContent.Cell seat(int row, int col, String number, SeatFlag... flags) {
        return new LayoutContent.Cell(row, col, LayoutContent.CellType.SEAT, number,
                flags.length == 0 ? null : List.of(flags));
    }

    public static LayoutContent.Cell cell(int row, int col, LayoutContent.CellType type) {
        return new LayoutContent.Cell(row, col, type, null, null);
    }

    /**
     * A one-deck minibus, 2+2 with an aisle in column 3: row 1 the driver and the
     * door, rows 2 and 3 seats 1 to 8, seat 1 priority, seat 8 a crew seat.
     */
    public static LayoutContent bus() {
        return new LayoutContent(1, null, null, new LayoutContent.Vehicle(LayoutContent.VehicleType.MINIBUS,
                List.of(new LayoutContent.Deck("L", "Lower deck", 3, 5, List.of(
                        cell(1, 1, LayoutContent.CellType.DRIVER),
                        cell(1, 5, LayoutContent.CellType.DOOR),
                        seat(2, 1, "1", SeatFlag.PRIORITY), seat(2, 2, "2"), seat(2, 4, "3"), seat(2, 5, "4"),
                        seat(3, 1, "5"), seat(3, 2, "6"), seat(3, 4, "7"), seat(3, 5, "8", SeatFlag.CREW))))));
    }

    /** Two decks: the lower deck with seats 1 and 2 and the stairs, the upper deck with seats 3A and 4. */
    public static LayoutContent doubleDecker() {
        return new LayoutContent(1, null, null, new LayoutContent.Vehicle(LayoutContent.VehicleType.BUS,
                List.of(new LayoutContent.Deck("L", null, 2, 2, List.of(
                                cell(1, 1, LayoutContent.CellType.STAIRS), seat(2, 1, "1"), seat(2, 2, "2"))),
                        new LayoutContent.Deck("U", "Upper deck", 1, 2, List.of(
                                seat(1, 1, "3A"), seat(1, 2, "4"))))));
    }

    public static LayoutContent stadium() {
        Section north = new Section("N1", "North Stand Lower", SectionType.SEATED, square(), 100, List.of("G1"),
                List.of(SectionFlag.FAMILY),
                List.of(
                        new Row("A", 1, 10, null, List.of(5), Map.of("1", List.of(SeatFlag.ACCESSIBLE)),
                                new Point(0.12, 0.12), new Point(0.38, 0.12)),
                        new Row("B", 1, 19, Numbering.ODD, null, null, null, null),
                        new Row("C", 2, 20, Numbering.EVEN, null, null, null, null)),
                null);
        Section terrace = new Section("S-TERRACE", "South Terrace", SectionType.STANDING, square(), 500,
                List.of("G2"), List.of(SectionFlag.AWAY_END), null, null);
        Section tables = new Section("VIP", "Hospitality", SectionType.UNITS, square(), 40, List.of("G1", "G2"),
                null, null,
                List.of(new Unit("T1", "Table 1", 10, new Point(0.5, 0.5), null),
                        new Unit("T2", "Table 2", 8, null, List.of(SeatFlag.ACCESSIBLE))));
        return new LayoutContent(1,
                List.of(new Gate("G1", "Gate 1", new Point(0.0, 0.5)), new Gate("G2", "Gate 2", null)),
                List.of(north, terrace, tables));
    }
}
