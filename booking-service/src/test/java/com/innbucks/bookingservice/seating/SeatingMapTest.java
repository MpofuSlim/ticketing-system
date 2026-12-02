package com.innbucks.bookingservice.seating;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeatingMapTest {

    @Test
    void seatsFollowTheNumberingRule_andCrewIsNeverSellable() {
        SeatingMap.Section n1 = SeatingMaps.map().section("n1");

        assertThat(n1.code()).isEqualTo("N1");
        assertThat(n1.row("b").numbers()).containsExactly(1, 3, 5, 9);
        assertThat(n1.row("A").isCrew(5)).isTrue();
        assertThat(n1.sellableSeatKeys()).hasSize(13).doesNotContain("N1:A:5")
                .contains("N1:A:1", "N1:A:10", "N1:B:9").doesNotContain("N1:B:7", "N1:B:2");
        assertThat(SeatingMaps.map().section("vip").sellableUnitKeys()).containsExactly("VIP:T1", "VIP:T2");
    }

    @Test
    void aSectionTypeThisBuildDoesNotKnow_isRefused() {
        SeatingMapContent content = new SeatingMapContent(1, List.of(
                new SeatingMapContent.Section("C", "Coach", "VEHICLE", 50, null, null)));

        assertThatThrownBy(() -> SeatingMap.of(SeatingMaps.VERSION, content))
                .isInstanceOf(SeatingMap.UnreadableMapException.class)
                .hasMessageContaining("VEHICLE");
    }

    @Test
    void gatesOf_namesEachSectionsGates_asTheMapNamesThem() {
        SeatingMap map = SeatingMaps.map();

        assertThat(map.gatesOf("n1")).extracting(com.innbucks.bookingservice.dto.SeatingGateDTO::label)
                .containsExactly("North Gate", "Gate 2");
        // A code in another letter case finds the same gate's name.
        assertThat(map.gatesOf("VIP")).extracting(com.innbucks.bookingservice.dto.SeatingGateDTO::getName)
                .containsExactly("Gate 2");
        assertThat(map.gatesOf("F")).isEmpty();
        assertThat(map.gatesOf("NOPE")).isEmpty();
    }

    @Test
    void aGateTheMapDoesNotName_keepsItsCode() {
        SeatingMap map = SeatingMap.of(SeatingMaps.VERSION, new SeatingMapContent(1, List.of(
                new SeatingMapContent.Section("S", "South", "STANDING", 10, null, null, List.of("X9", "x9")))));

        assertThat(map.gatesOf("S")).singleElement().satisfies(g -> {
            assertThat(g.getCode()).isEqualTo("X9");
            assertThat(g.getName()).isNull();
            assertThat(g.label()).isEqualTo("gate X9");
        });
    }

    @Test
    void aSectionWithAStandOrTier_printsThemBeforeThePlace() {
        SeatingMap map = SeatingMap.of(SeatingMaps.VERSION, new SeatingMapContent(1, List.of(
                new SeatingMapContent.Section("N1", "North 1", "SEATED", 20, List.of(
                        new SeatingMapContent.Row("A", 1, 10, null, null, null)), null, null,
                        " East  Stand ", "Upper"),
                new SeatingMapContent.Section("VIP", "VIP", "UNITS", 30, null, List.of(
                        new SeatingMapContent.Unit("T4", "Table 4", 6, null)), null, "East Stand", null),
                new SeatingMapContent.Section("GA", "Floor", "STANDING", 500, null, null, null, null, "Lower"),
                new SeatingMapContent.Section("S", "South", "STANDING", 10, null, null, null, " ", null))));

        assertThat(map.placeLabel("n1", "N1:A:12")).isEqualTo("East Stand, Upper, Section N1, Row A, Seat 12");
        assertThat(map.placeLabel("VIP", "VIP:T4")).isEqualTo("East Stand, Section VIP, T4");
        assertThat(map.placeLabel("GA", null)).isEqualTo("Lower, Section GA");
        assertThat(map.placeLabel("S", null)).as("blank names nothing: printed from the key as before").isNull();
        assertThat(SeatingMaps.map().placeLabel("N1", "N1:A:1")).as("a map with neither").isNull();
    }

    @Test
    void aLabelPastTheColumn_isLeftToTheKey() {
        String hundred = "x".repeat(100);
        SeatingMap map = SeatingMap.of(SeatingMaps.VERSION, new SeatingMapContent(1, List.of(
                new SeatingMapContent.Section("N1", "North 1", "STANDING", 20, null, null, null, hundred, hundred))));

        assertThat(map.placeLabel("N1", null)).hasSizeLessThanOrEqualTo(SeatingMap.MAX_LABEL);
        assertThat(map.placeLabel("N1", "N1:" + "y".repeat(300))).isNull();
    }

    /** Row 1 is seats 1-8 with an aisle after 4; row 2 is seats 1-6 with seat 4 removed and an aisle after it. */
    private static SeatingMap aisleMap() {
        return SeatingMap.of(SeatingMaps.VERSION, new SeatingMapContent(1, List.of(
                new SeatingMapContent.Section("B12", "Bay 12", "SEATED", 20, List.of(
                        new SeatingMapContent.Row("1", 1, 8, null, null, null, List.of(4)),
                        new SeatingMapContent.Row("2", 1, 6, null, List.of(4), null, List.of(4))), null))));
    }

    @Test
    void anAisle_separatesTheSeatsEitherSideOfIt_andNoOthers() {
        SeatingMap.Row row = aisleMap().section("B12").row("1");

        assertThat(row.aisleBetween(4, 5)).isTrue();
        assertThat(row.aisleBetween(5, 4)).isTrue();
        assertThat(row.aisleBetween(1, 8)).isTrue();
        assertThat(row.aisleBetween(3, 4)).isFalse();
        assertThat(row.aisleBetween(5, 6)).isFalse();
        assertThat(SeatingMaps.map().section("N1").row("A").aisleBetween(1, 10))
                .as("a row with no aisle").isFalse();
        assertThat(aisleMap().section("B12").row("2").aisleBetween(3, 5))
                .as("an aisle after a removed seat still falls between its neighbours").isTrue();
    }

    @Test
    void aBlocksRows_areSplitIntoRunsAtEachAisle() {
        SeatingPlanBlock whole = SeatingPlanBlock.builder().id(UUID.randomUUID()).categoryId(UUID.randomUUID())
                .kind(PlanBlockKind.SECTION).sectionCode("B12").build();

        assertThat(SeatingSale.rows(aisleMap(), whole)).containsExactly(
                List.of("B12:1:1", "B12:1:2", "B12:1:3", "B12:1:4"),
                List.of("B12:1:5", "B12:1:6", "B12:1:7", "B12:1:8"),
                List.of("B12:2:1", "B12:2:2", "B12:2:3"),
                List.of("B12:2:5", "B12:2:6"));

        SeatingPlanBlock someSeats = SeatingPlanBlock.builder().id(UUID.randomUUID()).categoryId(UUID.randomUUID())
                .kind(PlanBlockKind.SEATS).sectionCode("B12")
                .places(List.of("B12:1:3", "B12:1:4", "B12:1:5", "B12:1:6")).build();
        assertThat(SeatingSale.rows(aisleMap(), someSeats))
                .as("a seat block splits at the aisle too")
                .containsExactly(List.of("B12:1:3", "B12:1:4"), List.of("B12:1:5", "B12:1:6"));
    }
}
