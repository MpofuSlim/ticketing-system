package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** An event's own features and standing zones on its plan (TIC-141), against {@link SeatingMaps#map()}. */
class SeatingPlanZonesAndFeaturesTest {

    private static final UUID FLOOR = UUID.randomUUID();
    private static final UUID GOLD = UUID.randomUUID();
    private static final UUID GENERAL = UUID.randomUUID();
    private static final Set<UUID> CATEGORIES = Set.of(FLOOR, GOLD, GENERAL);

    private static SeatingMapContent.Point p(double x, double y) {
        return new SeatingMapContent.Point(x, y);
    }

    private static List<SeatingMapContent.Point> rect(double x1, double y1, double x2, double y2) {
        return List.of(p(x1, y1), p(x2, y1), p(x2, y2), p(x1, y2));
    }

    private static PlanRequest.Block zone(UUID category, int capacity, String name, List<SeatingMapContent.Point> shape) {
        return new PlanRequest.Block(null, category, PlanBlockKind.SECTION, "f", null, null, null, capacity, null,
                name, shape);
    }

    private static CheckedPlan check(List<PlanFeature> features, PlanRequest.Block... blocks) {
        return SeatingPlanValidator.check(new PlanRequest(SeatingMaps.VERSION, List.of(blocks), null, features),
                SeatingMaps.map(), CATEGORIES);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> problems(List<PlanFeature> features, PlanRequest.Block... blocks) {
        ApiProblemException e = catchThrowableOfType(ApiProblemException.class, () -> SeatingPlanValidator.check(
                new PlanRequest(SeatingMaps.VERSION, new ArrayList<>(List.of(blocks)), null, features),
                SeatingMaps.map(), CATEGORIES));
        assertThat(e).as("the plan should be refused").isNotNull();
        assertThat(e.getErrorCode()).isEqualTo(SeatingPlanValidator.INVALID);
        return (Map<String, String>) e.getExtra().get("blocks");
    }

    @Test
    void twoZones_splitOneStandingSection_withinItsApprovedCapacity() {
        CheckedPlan plan = check(null,
                zone(GOLD, 200, " Golden Circle ", rect(0.3, 0.1, 0.7, 0.25)),
                zone(FLOOR, 300, "General Floor", rect(0.1, 0.25, 0.9, 0.5)));

        assertThat(plan.blocks()).extracting(CheckedPlan.Block::zoneName).containsExactly("Golden Circle",
                "General Floor");
        assertThat(plan.blocks().get(0).zoneShape()).hasSize(4);
        assertThat(plan.totalPlaces()).isEqualTo(500);
        assertThat(plan.features()).as("none sent: the plan keeps its own").isNull();

        assertThat(problems(null, zone(GOLD, 200, "Golden Circle", rect(0.3, 0.1, 0.7, 0.25)),
                zone(FLOOR, 301, "General Floor", rect(0.1, 0.25, 0.9, 0.5))))
                .as("the zones never sell more than the section holds")
                .containsEntry("blocks[1].capacity", "The blocks on section F add up to 501 places, more than its 500.");
    }

    @Test
    void aZone_mustLieInsideItsSection_andBeOnAStandingSection() {
        assertThat(problems(null, zone(GOLD, 100, "Golden Circle", rect(0.5, 0.4, 0.95, 0.6))))
                .containsEntry("blocks[0].zoneShape", "The zone must lie inside section F.");
        assertThat(problems(null, zone(GOLD, 100, " ", rect(0.3, 0.1, 0.7, 0.25))))
                .containsEntry("blocks[0].zoneName", "A name is required.");
        assertThat(problems(null, zone(GOLD, 100, "Gold", List.of(p(0.3, 0.2), p(0.4, 0.2)))))
                .containsEntry("blocks[0].zoneShape", "A shape needs 3 to 200 points.");
        assertThat(problems(null, zone(GOLD, 100, "Gold", List.of(p(0.3, 0.2), p(1.4, 0.2), p(0.4, 0.3)))))
                .containsEntry("blocks[0].zoneShape[1]", "A point needs x and y between 0 and 1.");

        PlanRequest.Block seated = new PlanRequest.Block(null, GENERAL, PlanBlockKind.ROWS, "N1", List.of("A"), null,
                null, null, null, "Front rows", null);
        assertThat(problems(null, seated))
                .containsEntry("blocks[0].zoneName", "Only a block on a standing section has a zone.");
    }

    @Test
    void aZoneOnASectionWithNoOutline_isRefused() {
        SeatingMap noOutline = SeatingMap.of(SeatingMaps.VERSION, new SeatingMapContent(1, List.of(
                new SeatingMapContent.Section("F", "Field", "STANDING", 500, null, null))));
        ApiProblemException e = catchThrowableOfType(ApiProblemException.class, () -> SeatingPlanValidator.check(
                new PlanRequest(SeatingMaps.VERSION, List.of(zone(GOLD, 100, "Gold", rect(0.3, 0.1, 0.7, 0.25))),
                        null, null), noOutline, CATEGORIES));
        assertThat(e).isNotNull();
        assertThat(e.getExtra().get("blocks").toString())
                .contains("Section F has no outline on the map, so a zone can't be drawn in it.");
    }

    @Test
    void features_followTheLayoutRules_andAreStoredUpperCase() {
        CheckedPlan plan = check(List.of(
                        new PlanFeature("stage", " Main stage ", rect(0.4, 0.05, 0.6, 0.1), null, null),
                        new PlanFeature("SCREEN", null, rect(0.2, 0.05, 0.3, 0.1), null, true),
                        new PlanFeature("LABEL", "Pit", null, p(0.5, 0.2), false)),
                zone(FLOOR, 500, null, null));
        assertThat(plan.features()).extracting(PlanFeature::type).containsExactly("STAGE", "SCREEN", "LABEL");
        assertThat(plan.features().get(0).name()).isEqualTo("Main stage");
        assertThat(plan.features().get(1).above()).isTrue();
        assertThat(plan.features().get(2).above()).as("false is stored as absent").isNull();
        assertThat(check(List.of(), zone(FLOOR, 500, null, null)).features()).as("[] removes them").isEmpty();

        Map<String, String> bad = problems(Arrays.asList(
                        null,
                        new PlanFeature("HELIPAD", null, rect(0.4, 0.05, 0.6, 0.1), null, null),
                        new PlanFeature("LABEL", null, rect(0.4, 0.05, 0.6, 0.1), null, null),
                        new PlanFeature("STAGE", null, null, p(0.5, 0.5), null)),
                zone(FLOOR, 500, null, null));
        assertThat(bad)
                .containsEntry("features[0]", "A feature is required.")
                .containsEntry("features[2].name", "A name is required.")
                .containsEntry("features[2].at", "A label needs the point its text sits at.")
                .containsEntry("features[2].shape", "A label is a point: use at, not shape.")
                .containsEntry("features[3].shape", "A shape needs 3 to 200 points.")
                .containsEntry("features[3].at", "Only a label has at; this feature is drawn by its shape.");
        assertThat(bad.get("features[1].type")).startsWith("Unknown value \"HELIPAD\". Use one of: PITCH,");
    }

    @Test
    void featureHeights_are0To100Metres_keptAsSent_andALabelHasNone() {
        CheckedPlan plan = check(List.of(
                        new PlanFeature("STAGE", "Main stage", rect(0.4, 0.05, 0.6, 0.1), null, null, 1.8, null),
                        new PlanFeature("SCREEN", null, rect(0.2, 0.05, 0.3, 0.1), null, true, 8.0, 12.0)),
                zone(FLOOR, 500, null, null));
        assertThat(plan.features().get(0).heightMetres()).isEqualTo(1.8);
        assertThat(plan.features().get(0).baseMetres()).isNull();
        assertThat(plan.features().get(1).baseMetres()).isEqualTo(12.0);

        Map<String, String> bad = problems(List.of(
                        new PlanFeature("SCREEN", null, rect(0.2, 0.05, 0.3, 0.1), null, true, 100.5, -1.0),
                        new PlanFeature("LABEL", "Pit", null, p(0.5, 0.2), null, 2.0, 1.0)),
                zone(FLOOR, 500, null, null));
        assertThat(bad)
                .containsEntry("features[0].heightMetres", "Give a height between 0 and 100 metres.")
                .containsEntry("features[0].baseMetres", "Give a height between 0 and 100 metres.")
                .containsEntry("features[1].heightMetres", "A label has no height.")
                .containsEntry("features[1].baseMetres", "A label has no height.");
    }

    @Test
    void atMost200Features() {
        List<PlanFeature> many = new ArrayList<>();
        for (int i = 0; i <= SeatingPlanValidator.MAX_FEATURES; i++) {
            many.add(new PlanFeature("BAR", null, rect(0.1, 0.6, 0.2, 0.7), null, null));
        }
        assertThat(problems(many, zone(FLOOR, 500, null, null)))
                .containsEntry("features", "A plan can have at most 200 features.");
    }

    @Test
    void theTypeList_isEventServicesList() {
        assertThat(PlanFeature.TYPES).hasSize(20);
        assertThat(PlanFeature.TYPE_LIST.split(", ")).containsExactlyInAnyOrderElementsOf(PlanFeature.TYPES);
    }
}
