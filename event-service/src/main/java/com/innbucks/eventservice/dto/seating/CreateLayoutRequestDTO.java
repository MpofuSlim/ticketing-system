package com.innbucks.eventservice.dto.seating;

import com.innbucks.eventservice.entity.SeatingLayout;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/** {@code POST /seating-layouts} (TIC-33): a new layout and its first draft. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "CreateLayoutRequest")
public class CreateLayoutRequestDTO {

    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, defaultValue = "VENUE",
            description = "VENUE (the default) or VEHICLE (a bus's seat grid, TIC-74).")
    private SeatingLayout.Kind kind;

    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, example = "3f6c1a2b-8d4e-4f0a-9b1c-2d3e4f5a6b7c",
            description = "Conditional: required for a VENUE layout; must be left out for a VEHICLE layout.")
    private UUID venueId;

    @NotBlank(message = "Give the layout a name.")
    @Size(max = 120, message = "Use at most 120 characters.")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "Football")
    private String name;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
            description = "The map document (schema version 1): gates and sections for a VENUE layout, `vehicle` "
                    + "(decks of cells) for a VEHICLE layout. See the integration guide.")
    private Object content;
}
