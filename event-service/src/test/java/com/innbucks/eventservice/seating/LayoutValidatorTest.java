package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.exception.FieldErrorsException;
import com.innbucks.eventservice.seating.LayoutContent.Feature;
import com.innbucks.eventservice.seating.LayoutContent.FeatureType;
import com.innbucks.eventservice.seating.LayoutContent.Gate;
import com.innbucks.eventservice.seating.LayoutContent.Numbering;
import com.innbucks.eventservice.seating.LayoutContent.Point;
import com.innbucks.eventservice.seating.LayoutContent.Row;
import com.innbucks.eventservice.seating.LayoutContent.SeatFlag;
import com.innbucks.eventservice.seating.LayoutContent.Section;
import com.innbucks.eventservice.seating.LayoutContent.SectionType;
import com.innbucks.eventservice.seating.LayoutContent.Unit;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.innbucks.eventservice.seating.LayoutFixtures.row;
import static com.innbucks.eventservice.seating.LayoutFixtures.seated;
import static com.innbucks.eventservice.seating.LayoutFixtures.square;
import static com.innbucks.eventservice.seating.LayoutFixtures.stadium;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LayoutValidatorTest {

    private static final List<Gate> GATES = List.of(new Gate("G1", "Gate 1", null));

    private static Map<String, String> problems(Section... sections) {
        return LayoutValidator.problems(new LayoutContent(null, GATES, List.of(sections)));
    }

    private static Map<String, String> problemsOfRow(Row row) {
        return problems(seated("N1", 2000, List.of(row)));
    }

    @Test
    void aWholeStadium_isValid() {
        assertThat(LayoutValidator.problems(stadium())).isEmpty();
        LayoutValidator.validate(stadium());
    }

    @Test
    void nothing_isRefused() {
        assertThat(LayoutValidator.problems(null)).containsEntry("content", "A layout is required.");
        assertThat(LayoutValidator.problems(new LayoutContent(null, null, null)))
                .containsEntry("sections", "A layout needs at least one section.");
        assertThat(LayoutValidator.problems(new LayoutContent(2, null, stadium().sections())))
                .containsEntry("schemaVersion", "Only version 1 is supported.");
    }

    @Test
    void everyProblem_comesBackAtOnce_keyedByItsPlace_inOne400() {
        Section bad = new Section("N 1", "", null, List.of(new Point(0.1, 0.1)), 0, List.of("G9"), null, null, null);
        Section dup = seated("n1", 50, List.of(row("A", 1, 10)));
        Section dupOfDup = seated("N1", 50, List.of(row("A", 1, 10)));

        assertThatThrownBy(() -> LayoutValidator.validate(new LayoutContent(null, GATES, List.of(bad, dup, dupOfDup))))
                .isInstanceOf(FieldErrorsException.class)
                .hasMessage("Validation failed")
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("sections[0].code",
                                "The code is missing or invalid. Use 1 to 16 letters, digits or hyphens, starting with a letter or digit.")
                        .containsEntry("sections[0].name", "A name is required.")
                        .containsEntry("sections[0].shape", "A shape needs 3 to 200 points.")
                        .containsEntry("sections[0].capacity", "The approved capacity must be between 1 and 200000.")
                        .containsEntry("sections[0].gates[0]", "There is no gate G9 in this layout.")
                        .containsEntry("sections[0].type", "Choose STANDING, SEATED or UNITS.")
                        // Codes are unique whatever their letter case: keys never differ only in case.
                        .containsEntry("sections[2].code", "Another section already uses this code."));
    }

    @Test
    void shapePoints_mustSitOnTheMap() {
        List<Point> outside = List.of(new Point(0.1, 0.1), new Point(1.2, 0.1), new Point(0.2, 0.3));
        Section section = new Section("N1", "North", SectionType.STANDING, outside, 10, null, null, null, null);
        assertThat(problems(section)).containsEntry("sections[0].shape[1]", "A point needs x and y between 0 and 1.");

        List<Point> tooMany = new ArrayList<>();
        for (int i = 0; i < 201; i++) {
            tooMany.add(new Point(0.5, 0.5));
        }
        Section huge = new Section("N1", "North", SectionType.STANDING, tooMany, 10, null, null, null, null);
        assertThat(problems(huge)).containsEntry("sections[0].shape", "A shape needs 3 to 200 points.");

        List<Point> notANumber = List.of(new Point(Double.NaN, 0.1), new Point(0.2, 0.1), new Point(0.2, 0.3));
        Section nan = new Section("N1", "North", SectionType.STANDING, notANumber, 10, null, null, null, null);
        assertThat(problems(nan)).containsKey("sections[0].shape[0]");
    }

    @Test
    void gates_haveUniqueCodes_andSectionsNameRealOnes() {
        LayoutContent content = new LayoutContent(null,
                List.of(new Gate("G1", "Gate 1", null), new Gate("g1", "Again", null), new Gate("G2", null, null)),
                List.of(new Section("N1", "North", SectionType.STANDING, square(), 10, List.of("G1", "G1"), null, null, null)));
        assertThat(LayoutValidator.problems(content))
                .containsEntry("gates[1].code", "Another gate already uses this code.")
                .containsEntry("gates[2].name", "A name is required.")
                .containsEntry("sections[0].gates[1]", "Gate G1 is listed twice.");
    }

    @Test
    void standing_hasNoRowsOrUnits() {
        Section standing = new Section("T", "Terrace", SectionType.STANDING, square(), 10, null, null,
                List.of(row("A", 1, 2)), List.of(new Unit("U", "U", 2, null, null)));
        assertThat(problems(standing))
                .containsEntry("sections[0].rows", "A standing section has no rows.")
                .containsEntry("sections[0].units", "A standing section has no units.");
    }

    @Test
    void seated_needsRows_withValidLabels_unique_inTheSection() {
        assertThat(problems(seated("N1", 10, List.of())))
                .containsEntry("sections[0].rows", "A seated section needs at least one row.");
        assertThat(problems(seated("N1", 100, List.of(row("A", 1, 5), row("a", 1, 5), row("A:1", 1, 5)))))
                .containsEntry("sections[0].rows[1].label", "Another row in this section already uses this label.")
                .containsEntry("sections[0].rows[2].label",
                        "The row label is missing or invalid. Use 1 to 8 letters or digits.");
    }

    @Test
    void seatNumbers_mustRunForwards_inRange() {
        assertThat(problemsOfRow(row("A", 0, 5)))
                .containsEntry("sections[0].rows[0].seatFrom", "The first seat number must be between 1 and 9999.");
        assertThat(problemsOfRow(row("A", 5, 4))).containsKey("sections[0].rows[0].seatTo");
        assertThat(problemsOfRow(row("A", 1, 1001)))
                .containsEntry("sections[0].rows[0].seatTo", "A row can have at most 1000 seats.");
    }

    @Test
    void oddAndEvenRows_startAndEndOnTheirOwnNumbers() {
        assertThat(problemsOfRow(new Row("A", 2, 9, Numbering.ODD, null, null, null, null)))
                .containsEntry("sections[0].rows[0].seatFrom",
                        "The row is numbered with odd numbers only, so the first seat must be odd.");
        assertThat(problemsOfRow(new Row("A", 2, 9, Numbering.EVEN, null, null, null, null)))
                .containsEntry("sections[0].rows[0].seatTo",
                        "The row is numbered with even numbers only, so the last seat must be even.");
    }

    @Test
    void removedSeats_areSeatsOfTheRow_onceEach_andLeaveOneSeat() {
        Row row = new Row("A", 1, 9, Numbering.ODD, List.of(3, 3, 4, 11), null, null, null);
        assertThat(problemsOfRow(row))
                .containsEntry("sections[0].rows[0].removedSeats[1]", "Seat 3 is listed twice.")
                .containsEntry("sections[0].rows[0].removedSeats[2]", "Seat 4 is not in this row.")
                .containsEntry("sections[0].rows[0].removedSeats[3]", "Seat 11 is not in this row.");

        assertThat(problemsOfRow(new Row("A", 1, 2, null, List.of(1, 2), null, null, null)))
                .containsEntry("sections[0].rows[0].removedSeats", "A row needs at least one seat.");
    }

    @Test
    void seatFlags_nameRealSeats_writtenOneWay() {
        Row row = new Row("A", 1, 10, null, List.of(4), Map.of(
                "4", List.of(SeatFlag.ACCESSIBLE),
                "11", List.of(SeatFlag.ACCESSIBLE),
                "02", List.of(SeatFlag.ACCESSIBLE),
                "3", List.of(),
                "5", List.of(SeatFlag.CREW, SeatFlag.CREW)), null, null);
        assertThat(problemsOfRow(row))
                .containsEntry("sections[0].rows[0].seatFlags.4", "There is no seat 4 in this row.")
                .containsEntry("sections[0].rows[0].seatFlags.11", "There is no seat 11 in this row.")
                .containsEntry("sections[0].rows[0].seatFlags.02", "There is no seat 02 in this row.")
                .containsEntry("sections[0].rows[0].seatFlags.3", "List at least one flag, or leave the seat out.")
                .containsEntry("sections[0].rows[0].seatFlags.5", "Flag CREW is listed twice.");
    }

    @Test
    void rowPositions_comeInPairs() {
        Row row = new Row("A", 1, 10, null, null, null, new Point(0.1, 0.1), null);
        assertThat(problemsOfRow(row))
                .containsEntry("sections[0].rows[0].end", "Give both the first and the last seat's position, or neither.");
    }

    @Test
    void seats_neverExceedTheApprovedCapacity() {
        assertThat(problems(seated("N1", 9, List.of(row("A", 1, 10)))))
                .containsEntry("sections[0].capacity", "The section has 10 seats, more than its approved capacity of 9.");
        // Removed seats are not seats.
        assertThat(problems(seated("N1", 9, List.of(new Row("A", 1, 10, null, List.of(5), null, null, null)))))
                .isEmpty();
    }

    @Test
    void units_haveCodes_capacities_andFitTheSection() {
        Section units = new Section("VIP", "Boxes", SectionType.UNITS, square(), 15, null, null,
                List.of(row("A", 1, 2)),
                List.of(new Unit("B1", "Box 1", 10, null, null), new Unit("b1", "Box 2", 10, null, null),
                        new Unit("B3", "Box 3", 0, null, null)));
        assertThat(problems(units))
                .containsEntry("sections[0].rows", "A section of units has units, not rows.")
                .containsEntry("sections[0].units[1].code", "Another unit in this section already uses this code.")
                .containsEntry("sections[0].units[2].capacity", "A unit holds between 1 and 100 people.")
                .containsEntry("sections[0].capacity", "Its units hold 20 people, more than its approved capacity of 15.");

        Section empty = new Section("VIP", "Boxes", SectionType.UNITS, square(), 15, null, null, null, List.of());
        assertThat(problems(empty)).containsEntry("sections[0].units", "A section of units needs at least one unit.");
    }

    @Test
    void aLayout_isBounded() {
        List<Section> sections = new ArrayList<>();
        for (int s = 0; s < 151; s++) {
            List<Row> rows = new ArrayList<>();
            for (int r = 0; r < 10; r++) {
                rows.add(row("R" + r, 1, 100));
            }
            sections.add(seated("S" + s, 1000, rows));
        }
        assertThat(LayoutValidator.problems(new LayoutContent(null, GATES, sections)))
                .containsEntry("sections", "A layout can have at most 150000 seats; this one has 151000.");
    }

    @Test
    void theAnswer_isCapped() {
        List<Section> sections = new ArrayList<>();
        for (int s = 0; s < 300; s++) {
            sections.add(new Section(null, null, SectionType.STANDING, null, null, null, null, null, null));
        }
        Map<String, String> problems = LayoutValidator.problems(new LayoutContent(null, GATES, sections));
        assertThat(problems).hasSize(LayoutValidator.MAX_ERRORS + 1)
                .containsEntry("content", "There are more problems. Fix these and save again to see the rest.");
    }

    @Test
    void summary_countsWhatTheDocumentHolds() {
        assertThat(LayoutSummary.of(stadium())).isEqualTo(new LayoutSummary(3, 29, 2, 500, 640));
    }

    @Test
    void seatKeys_areStable_andFollowTheNumbering() {
        List<String> keys = SeatKeys.all(stadium());
        assertThat(keys).hasSize(31)
                .startsWith("N1:A:1", "N1:A:2", "N1:A:3", "N1:A:4", "N1:A:6")
                .contains("N1:B:1", "N1:B:19", "N1:C:2", "N1:C:20", "VIP:T1", "VIP:T2")
                .doesNotContain("N1:A:5", "N1:B:2", "N1:C:1")
                .doesNotHaveDuplicates();
    }

    @Test
    void codec_roundTrips_stampsTheSchema_andRefusesUnknownFields() {
        LayoutContent unstamped = new LayoutContent(null, stadium().gates(), stadium().sections());
        String stored = LayoutContentCodec.write(unstamped);
        assertThat(stored).doesNotContain("null");
        assertThat(LayoutContentCodec.read(stored)).isEqualTo(stadium());

        assertThatThrownBy(() -> LayoutContentCodec.read(
                "{\"schemaVersion\":1,\"sections\":[{\"code\":\"N1\",\"seatsTo\":4}]}"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> LayoutContentCodec.read("{\"sections\":[]} {}"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aisles_fallBetweenTwoSeatsOfTheRow_onceEach() {
        Row row = new Row("A", 1, 9, Numbering.ODD, List.of(5), null, List.of(3, 5, 4, 9, 3, 11), null, null);
        assertThat(problemsOfRow(row))
                .doesNotContainKey("sections[0].rows[0].aisleAfter[0]")
                .as("an aisle after a removed seat is still an aisle")
                .doesNotContainKey("sections[0].rows[0].aisleAfter[1]")
                .containsEntry("sections[0].rows[0].aisleAfter[2]", "Seat 4 is not in this row.")
                .containsEntry("sections[0].rows[0].aisleAfter[3]",
                        "An aisle falls between two seats: seat 9 is the last in the row.")
                .containsEntry("sections[0].rows[0].aisleAfter[4]", "Seat 3 is listed twice.")
                .containsEntry("sections[0].rows[0].aisleAfter[5]", "Seat 11 is not in this row.");

        assertThat(problemsOfRow(new Row("1", 1, 28, null, null, null, List.of(14), null, null))).isEmpty();
    }

    @Test
    void aSectionsGroup_isOptional_butNamedLikeAName() {
        Section east = new Section("B12", "Bay 12", "East Stand", SectionType.SEATED, square(), 30, null, null,
                List.of(row("1", 1, 28)), null);
        assertThat(problems(east)).isEmpty();

        Section blank = new Section("B12", "Bay 12", " ", SectionType.SEATED, square(), 30, null, null,
                List.of(row("1", 1, 28)), null);
        assertThat(problems(blank)).containsEntry("sections[0].group", "A name is required.");
    }

    @Test
    void codec_keepsAislesAndGroups_andTheKeysDoNotChange() {
        Section east = new Section("B12", "Bay 12", "East Stand", SectionType.SEATED, square(), 30, null, null,
                List.of(new Row("1", 1, 28, null, null, null, List.of(14), null, null)), null);
        LayoutContent content = new LayoutContent(LayoutContent.SCHEMA_VERSION, GATES, List.of(east));

        String stored = LayoutContentCodec.write(content);
        assertThat(stored).contains("\"group\":\"East Stand\"").contains("\"aisleAfter\":[14]");
        assertThat(LayoutContentCodec.read(stored)).isEqualTo(content);
        assertThat(SeatKeys.all(content)).hasSize(28).contains("B12:1:14", "B12:1:15");
    }

    private static Map<String, String> problemsOfFeatures(List<Feature> features) {
        return LayoutValidator.problems(new LayoutContent(null, stadium().gates(), stadium().sections(), null, features));
    }

    @Test
    void features_areDrawnNeverSold_aLabelIsAPoint_everythingElseAnOutline() {
        List<Feature> good = List.of(
                new Feature(FeatureType.PITCH, "Pitch", square(), null, null),
                new Feature(FeatureType.SCREEN, null, square(), null, true),
                new Feature(FeatureType.LABEL, "North", null, new Point(0.5, 0.05), null));
        assertThat(problemsOfFeatures(good)).isEmpty();

        Map<String, String> bad = problemsOfFeatures(java.util.Arrays.asList(
                null,
                new Feature(null, "Pitch", square(), null, null),
                new Feature(FeatureType.LABEL, null, square(), null, null),
                new Feature(FeatureType.STAGE, "Stage", null, new Point(0.5, 0.5), null),
                new Feature(FeatureType.TOILETS, " ", List.of(new Point(0.1, 0.1)), null, null),
                new Feature(FeatureType.LABEL, "Out", null, new Point(1.5, 0.5), null)));
        assertThat(bad)
                .containsEntry("features[0]", "A feature is required.")
                .containsEntry("features[1].type", "Choose the feature's type, e.g. PITCH, STAGE or LABEL.")
                .containsEntry("features[2].name", "A name is required.")
                .containsEntry("features[2].at", "A label needs the point its text sits at.")
                .containsEntry("features[2].shape", "A label is a point: use at, not shape.")
                .containsKey("features[3].shape")
                .containsEntry("features[3].at", "Only a label has at; this feature is drawn by its shape.")
                .containsEntry("features[4].name", "A name is required.")
                .containsKey("features[4].shape")
                .containsEntry("features[5].at", "A point needs x and y between 0 and 1.");
    }

    @Test
    void atMost200Features() {
        List<Feature> many = new ArrayList<>();
        for (int i = 0; i <= LayoutValidator.MAX_FEATURES; i++) {
            many.add(new Feature(FeatureType.BAR, null, square(), null, null));
        }
        assertThat(problemsOfFeatures(many)).containsEntry("features", "A map can have at most 200 features.");
        assertThat(problemsOfFeatures(many.subList(0, LayoutValidator.MAX_FEATURES))).isEmpty();
    }

    @Test
    void aVehicle_hasNoFeatures() {
        LayoutContent bus = LayoutFixtures.bus();
        LayoutContent withFeatures = new LayoutContent(null, null, null, bus.vehicle(),
                List.of(new Feature(FeatureType.STAIRS, null, square(), null, null)));
        assertThat(LayoutValidator.problems(withFeatures))
                .containsEntry("features", "A vehicle layout has no features.");
    }

    @Test
    void aSectionsLevel_isOptional_butNamedLikeAName() {
        Section upper = new Section("B12", "Bay 12", "East Stand", "Upper", SectionType.SEATED, square(), 30, null,
                null, List.of(row("1", 1, 28)), null);
        assertThat(problems(upper)).isEmpty();

        Section blank = new Section("B12", "Bay 12", null, "", SectionType.SEATED, square(), 30, null, null,
                List.of(row("1", 1, 28)), null);
        assertThat(problems(blank)).containsEntry("sections[0].level", "A name is required.");
    }

    @Test
    void aCurvedRow_needsItsEnds_andAPointOnTheMap() {
        Point a = new Point(0.1, 0.5);
        Point b = new Point(0.9, 0.5);
        assertThat(problemsOfRow(new Row("1", 1, 28, null, null, null, null, a, b, new Point(0.5, 0.4)))).isEmpty();
        assertThat(problemsOfRow(new Row("1", 1, 28, null, null, null, null, a, null, new Point(0.5, 0.4))))
                .containsEntry("sections[0].rows[0].via",
                        "A curved row needs the first and the last seat's position too.");
        assertThat(problemsOfRow(new Row("1", 1, 28, null, null, null, null, a, b, new Point(0.5, -0.1))))
                .containsEntry("sections[0].rows[0].via", "A point needs x and y between 0 and 1.");
    }

    @Test
    void codec_keepsFeaturesLevelsAndCurves_andTheKeysDoNotChange() {
        Section east = new Section("B12", "Bay 12", "East Stand", "Upper", SectionType.SEATED, square(), 30, null,
                null, List.of(new Row("1", 1, 28, null, null, null, null, new Point(0.1, 0.5), new Point(0.9, 0.5),
                        new Point(0.5, 0.4))), null);
        LayoutContent content = new LayoutContent(LayoutContent.SCHEMA_VERSION, GATES, List.of(east), null,
                List.of(new Feature(FeatureType.PITCH, "Pitch", square(), null, null)));

        String stored = LayoutContentCodec.write(content);
        assertThat(stored).contains("\"level\":\"Upper\"").contains("\"via\":").contains("\"PITCH\"");
        assertThat(LayoutContentCodec.read(stored)).isEqualTo(content);
        assertThat(SeatKeys.all(content)).hasSize(28).contains("B12:1:14");
        assertThat(LayoutContentCodec.write(stadium())).doesNotContain("features").doesNotContain("level");
    }

    // ------------------------------------------------------------ TIC-144: real size and heights

    private static Section standing(String code, LayoutContent.Rake rake) {
        return new Section(code, "Terrace", null, null, SectionType.STANDING, square(), 500, null, null, null, null,
                rake);
    }

    private static Section raked(LayoutContent.Rake rake) {
        return new Section("B12", "Bay 12", null, "Upper", SectionType.SEATED, square(), 30, null, null,
                List.of(row("1", 1, 28)), null, rake);
    }

    @Test
    void scale_isOptional_andBetween5And2000Metres() {
        LayoutContent stadium = stadium();
        java.util.function.Function<LayoutContent.Scale, Map<String, String>> withScale = scale ->
                LayoutValidator.problems(new LayoutContent(null, stadium.gates(), stadium.sections(), null, null,
                        scale));
        assertThat(withScale.apply(null)).isEmpty();
        assertThat(withScale.apply(new LayoutContent.Scale(230.0))).isEmpty();
        assertThat(withScale.apply(new LayoutContent.Scale(5.0))).isEmpty();
        assertThat(withScale.apply(new LayoutContent.Scale(2000.0))).isEmpty();
        for (Double bad : java.util.Arrays.asList(null, 4.9, 2000.5, -1.0, Double.NaN)) {
            assertThat(withScale.apply(new LayoutContent.Scale(bad)))
                    .containsEntry("scale.widthMetres", "Give the map's width in metres, between 5 and 2000.");
        }
    }

    @Test
    void aRake_raisesASection_butAStandingSectionHasNoRowsToRise() {
        assertThat(problems(raked(new LayoutContent.Rake(2.5, 0.4)))).isEmpty();
        assertThat(problems(raked(new LayoutContent.Rake(12.0, null)))).isEmpty();
        assertThat(problems(raked(new LayoutContent.Rake(null, 0.0)))).isEmpty();
        assertThat(problems(standing("T1", new LayoutContent.Rake(1.0, null)))).isEmpty();

        assertThat(problems(standing("T1", new LayoutContent.Rake(1.0, 0.3))))
                .containsEntry("sections[0].rake.rowRiseMetres", "A standing section has no rows to rise.");
        assertThat(problems(raked(new LayoutContent.Rake(null, null))))
                .containsEntry("sections[0].rake", "Give frontHeightMetres, rowRiseMetres or both, or leave rake out.");
        assertThat(problems(raked(new LayoutContent.Rake(100.5, 2.1))))
                .containsEntry("sections[0].rake.frontHeightMetres",
                        "The front row's height must be between 0 and 100 metres.")
                .containsEntry("sections[0].rake.rowRiseMetres", "Each row may rise between 0 and 2 metres.");
        assertThat(problems(raked(new LayoutContent.Rake(-0.1, -0.1))))
                .containsKey("sections[0].rake.frontHeightMetres")
                .containsKey("sections[0].rake.rowRiseMetres");
    }

    @Test
    void aFeaturesHeights_are0To100Metres_andALabelHasNone() {
        assertThat(problemsOfFeatures(List.of(
                new Feature(FeatureType.STAGE, "Main stage", square(), null, null, 1.8, null),
                new Feature(FeatureType.SCREEN, null, square(), null, true, 8.0, 12.0),
                new Feature(FeatureType.BARRIER, null, square(), null, null, 0.0, 0.0)))).isEmpty();

        assertThat(problemsOfFeatures(List.of(
                new Feature(FeatureType.SCREEN, null, square(), null, true, 100.1, -1.0),
                new Feature(FeatureType.LABEL, "North", null, new Point(0.5, 0.05), null, 3.0, 1.0))))
                .containsEntry("features[0].heightMetres", "Give a height between 0 and 100 metres.")
                .containsEntry("features[0].baseMetres", "Give a height between 0 and 100 metres.")
                .containsEntry("features[1].heightMetres", "A label has no height.")
                .containsEntry("features[1].baseMetres", "A label has no height.");
    }

    @Test
    void aVehicle_hasNoScale() {
        LayoutContent bus = LayoutFixtures.bus();
        assertThat(LayoutValidator.problems(new LayoutContent(null, null, null, bus.vehicle(), null,
                new LayoutContent.Scale(12.0))))
                .containsEntry("scale", "A vehicle layout has no scale: apps draw its seat grid.");
    }

    @Test
    void codec_keepsScaleRakeAndHeights_andTheKeysDoNotChange() {
        LayoutContent content = new LayoutContent(LayoutContent.SCHEMA_VERSION, GATES,
                List.of(raked(new LayoutContent.Rake(2.5, 0.4))), null,
                List.of(new Feature(FeatureType.SCREEN, null, square(), null, true, 8.0, 12.0)),
                new LayoutContent.Scale(230.0));

        String stored = LayoutContentCodec.write(content);
        assertThat(stored).contains("\"scale\":{\"widthMetres\":230.0}")
                .contains("\"rake\":{\"frontHeightMetres\":2.5,\"rowRiseMetres\":0.4}")
                .contains("\"heightMetres\":8.0").contains("\"baseMetres\":12.0");
        assertThat(LayoutContentCodec.read(stored)).isEqualTo(content);
        assertThat(SeatKeys.all(content)).hasSize(28).contains("B12:1:14");
        assertThat(LayoutContentCodec.write(stadium())).doesNotContain("scale").doesNotContain("rake")
                .doesNotContain("Metres");
    }
}
