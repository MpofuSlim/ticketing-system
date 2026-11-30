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

/** A small valid venue: a seated stand, a standing terrace and a row of hospitality tables. */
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
