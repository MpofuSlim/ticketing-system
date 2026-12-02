package com.innbucks.bookingservice.seating;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PlanGeometryTest {

    private static SeatingMapContent.Point p(double x, double y) {
        return new SeatingMapContent.Point(x, y);
    }

    private static final List<SeatingMapContent.Point> SQUARE = List.of(p(0.1, 0.1), p(0.9, 0.1), p(0.9, 0.5),
            p(0.1, 0.5));

    /** An L: the square without its top right quarter. */
    private static final List<SeatingMapContent.Point> L_SHAPE = List.of(p(0.1, 0.1), p(0.5, 0.1), p(0.5, 0.3),
            p(0.9, 0.3), p(0.9, 0.5), p(0.1, 0.5));

    @Test
    void aZoneWellInside_orTouchingTheEdge_isInside() {
        assertThat(PlanGeometry.inside(List.of(p(0.3, 0.2), p(0.6, 0.2), p(0.6, 0.4)), SQUARE)).isTrue();
        assertThat(PlanGeometry.inside(SQUARE, SQUARE)).as("the whole section").isTrue();
        assertThat(PlanGeometry.inside(List.of(p(0.1, 0.1), p(0.5, 0.1), p(0.3, 0.3)), SQUARE))
                .as("corners on the edge").isTrue();
    }

    @Test
    void aZonePartlyOutside_isNot() {
        assertThat(PlanGeometry.inside(List.of(p(0.3, 0.2), p(0.95, 0.2), p(0.6, 0.4)), SQUARE)).isFalse();
        assertThat(PlanGeometry.inside(List.of(p(0.0, 0.0), p(0.05, 0.0), p(0.05, 0.05)), SQUARE)).isFalse();
    }

    @Test
    void aZoneCuttingAcrossANotch_isNot_evenWithEveryCornerInside() {
        // Corners in the two arms of the L; the edge between them crosses the missing quarter.
        List<SeatingMapContent.Point> zone = List.of(p(0.2, 0.12), p(0.85, 0.4), p(0.2, 0.45));
        assertThat(zone).allMatch(c -> PlanGeometry.containsOrTouches(L_SHAPE, c.x(), c.y()));
        assertThat(PlanGeometry.inside(zone, L_SHAPE)).isFalse();
        assertThat(PlanGeometry.inside(List.of(p(0.2, 0.35), p(0.8, 0.35), p(0.8, 0.45), p(0.2, 0.45)), L_SHAPE))
                .as("the bottom arm alone").isTrue();
    }
}
