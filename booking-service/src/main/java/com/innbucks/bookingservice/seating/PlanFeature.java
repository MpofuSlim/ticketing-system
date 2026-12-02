package com.innbucks.bookingservice.seating;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Set;

/**
 * Something an EVENT puts on its map and never sells (TIC-141): this show's
 * stage, its screens, a bar in the field. The same shape as a layout's own
 * features (event-service, TIC-138), and kept apart from them: the layout's
 * belong to the venue and are reviewed; these belong to one event and are
 * not. A {@code LABEL} is a name at a point ({@code at}); every other type is
 * an outline ({@code shape}) with an optional name.
 */
@Schema(name = "SeatingPlanFeature")
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record PlanFeature(
        @Schema(description = "Required. One of " + PlanFeature.TYPE_LIST + ".", example = "STAGE") String type,
        @Schema(description = "Conditional: required for a LABEL; optional otherwise. 1 to 100 characters.",
                example = "Main stage") String name,
        @Schema(description = "Conditional: required for every type but LABEL (3 to 200 points, 0 to 1), and "
                + "refused on a LABEL.") List<SeatingMapContent.Point> shape,
        @Schema(description = "Conditional: required for a LABEL (where its text sits), and refused otherwise.")
        SeatingMapContent.Point at,
        @Schema(description = "Optional, default false: draw it over the sections (a screen).") Boolean above) {

    /** The types, exactly event-service's {@code LayoutContent.FeatureType}: change both together. */
    public static final Set<String> TYPES = Set.of(
            "PITCH", "TRACK", "COURT", "RING",
            "STAGE", "SCREEN", "SOUND_DESK", "DANCE_FLOOR",
            "EXIT", "WALKWAY", "STAIRS", "BARRIER",
            "BAR", "FOOD", "TOILETS", "FIRST_AID", "MERCHANDISE", "PARKING",
            "LABEL", "OTHER");

    static final String TYPE_LIST = "PITCH, TRACK, COURT, RING, STAGE, SCREEN, SOUND_DESK, DANCE_FLOOR, EXIT, "
            + "WALKWAY, STAIRS, BARRIER, BAR, FOOD, TOILETS, FIRST_AID, MERCHANDISE, PARKING, LABEL, OTHER";

    public static final String LABEL = "LABEL";
}
