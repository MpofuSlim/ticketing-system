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
 * an outline ({@code shape}) with an optional name. Any but a label may say
 * how tall it is and how high it starts (TIC-144), for clients that draw the
 * venue in 3D: drawn only, like the rest.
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
        @Schema(description = "Optional, default false: draw it over the sections (a screen).") Boolean above,
        @Schema(description = "Optional, 0 to 100: how tall it is in metres (a stage's deck, a screen's panel). "
                + "Refused on a LABEL (TIC-144).", example = "1.8") Double heightMetres,
        @Schema(description = "Optional, 0 to 100, default 0: how far above the ground it starts in metres "
                + "(a screen hung over a stand). Refused on a LABEL (TIC-144).", example = "12") Double baseMetres) {

    /** A feature with no heights (the shape before TIC-144). */
    public PlanFeature(String type, String name, List<SeatingMapContent.Point> shape, SeatingMapContent.Point at,
                       Boolean above) {
        this(type, name, shape, at, above, null, null);
    }

    /** The most a height may be, in metres; the same as event-service's layout features. */
    public static final double MAX_METRES = 100;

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
