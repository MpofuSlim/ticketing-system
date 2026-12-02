package com.innbucks.bookingservice.seating;

import java.util.List;

/**
 * Whether one outline lies inside another (TIC-141): a standing zone inside
 * its section. Both are simple polygons in map fractions. Inside = every
 * corner of the zone inside the section or on its edge, and no edge of the
 * zone properly crossing an edge of the section (so a zone cannot cut across
 * a notch of an L-shaped section with all its corners inside).
 */
final class PlanGeometry {

    /** How close to an edge still counts as on it: far below what a map can draw. */
    private static final double EPSILON = 1e-9;

    private PlanGeometry() {
    }

    static boolean inside(List<SeatingMapContent.Point> zone, List<SeatingMapContent.Point> outline) {
        if (zone == null || outline == null || outline.size() < 3) {
            return false;
        }
        for (SeatingMapContent.Point p : zone) {
            if (!containsOrTouches(outline, p.x(), p.y())) {
                return false;
            }
        }
        int n = zone.size();
        int m = outline.size();
        for (int i = 0; i < n; i++) {
            SeatingMapContent.Point a = zone.get(i);
            SeatingMapContent.Point b = zone.get((i + 1) % n);
            for (int j = 0; j < m; j++) {
                SeatingMapContent.Point c = outline.get(j);
                SeatingMapContent.Point d = outline.get((j + 1) % m);
                if (properlyCross(a, b, c, d)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Ray casting, with a point on an edge counted as inside. */
    static boolean containsOrTouches(List<SeatingMapContent.Point> polygon, double x, double y) {
        boolean in = false;
        int n = polygon.size();
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = polygon.get(i).x();
            double yi = polygon.get(i).y();
            double xj = polygon.get(j).x();
            double yj = polygon.get(j).y();
            if (onSegment(xj, yj, xi, yi, x, y)) {
                return true;
            }
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) {
                in = !in;
            }
        }
        return in;
    }

    private static boolean onSegment(double ax, double ay, double bx, double by, double px, double py) {
        double cross = (bx - ax) * (py - ay) - (by - ay) * (px - ax);
        if (Math.abs(cross) > EPSILON) {
            return false;
        }
        return px >= Math.min(ax, bx) - EPSILON && px <= Math.max(ax, bx) + EPSILON
                && py >= Math.min(ay, by) - EPSILON && py <= Math.max(ay, by) + EPSILON;
    }

    /** The two segments cross at a point inside both (touching at an end or along a line is not crossing). */
    private static boolean properlyCross(SeatingMapContent.Point a, SeatingMapContent.Point b,
                                         SeatingMapContent.Point c, SeatingMapContent.Point d) {
        double d1 = orient(c, d, a);
        double d2 = orient(c, d, b);
        double d3 = orient(a, b, c);
        double d4 = orient(a, b, d);
        return ((d1 > EPSILON && d2 < -EPSILON) || (d1 < -EPSILON && d2 > EPSILON))
                && ((d3 > EPSILON && d4 < -EPSILON) || (d3 < -EPSILON && d4 > EPSILON));
    }

    private static double orient(SeatingMapContent.Point a, SeatingMapContent.Point b, SeatingMapContent.Point c) {
        return (b.x() - a.x()) * (c.y() - a.y()) - (b.y() - a.y()) * (c.x() - a.x());
    }
}
