package com.innbucks.bookingservice.seating;

import org.junit.jupiter.api.Test;

import java.util.List;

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
}
