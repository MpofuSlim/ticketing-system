package com.innbucks.bookingservice.seating;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A small test map: standing section F (500, outlined 0.1-0.9 by 0.1-0.5), seated N1 (row A seats 1-10 with
 * seat 5 for crew, row B odd seats 1-9 without 7), units VIP (T1, T2, and T3
 * for crew). Gates: G1 "North Gate" and G2 "Gate 2" serve N1, G2 serves VIP,
 * none serves F.
 */
final class SeatingMaps {

    static final UUID VERSION = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");

    private SeatingMaps() {
    }

    static SeatingMapContent content() {
        return new SeatingMapContent(1, List.of(
                new SeatingMapContent.Gate("G1", "North Gate"),
                new SeatingMapContent.Gate("G2", "Gate 2")), List.of(
                new SeatingMapContent.Section("F", "Field", "STANDING", 500, null, null, null, null, null,
                        List.of(new SeatingMapContent.Point(0.1, 0.1), new SeatingMapContent.Point(0.9, 0.1),
                                new SeatingMapContent.Point(0.9, 0.5), new SeatingMapContent.Point(0.1, 0.5))),
                new SeatingMapContent.Section("N1", "North 1", "SEATED", 20, List.of(
                        new SeatingMapContent.Row("A", 1, 10, null, null, Map.of("5", List.of("CREW"))),
                        new SeatingMapContent.Row("B", 1, 9, "ODD", List.of(7), null)), null,
                        List.of("G1", "G2")),
                new SeatingMapContent.Section("VIP", "VIP boxes", "UNITS", 30, null, List.of(
                        new SeatingMapContent.Unit("T1", "Table 1", 10, null),
                        new SeatingMapContent.Unit("T2", "Table 2", 10, List.of("ACCESSIBLE")),
                        new SeatingMapContent.Unit("T3", "Crew table", 10, List.of("CREW"))),
                        List.of("g2"))));
    }

    static SeatingMap map() {
        return SeatingMap.of(VERSION, content());
    }
}
