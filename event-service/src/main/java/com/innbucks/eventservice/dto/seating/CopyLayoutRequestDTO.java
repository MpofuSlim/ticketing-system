package com.innbucks.eventservice.dto.seating;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/** {@code POST /seating-layouts/copy} (TIC-33): a version you can see, copied into a new layout of your own. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "CopyLayoutRequest")
public class CopyLayoutRequestDTO {

    @NotNull(message = "Pick the version to copy.")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d")
    private UUID fromVersionId;

    @Size(max = 120, message = "Use at most 120 characters.")
    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, example = "Football, my version",
            description = "Defaults to the source layout's name with \" (copy)\".")
    private String name;

    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED,
            description = "Defaults to the source layout's venue. Must be left out when copying a VEHICLE layout.")
    private UUID venueId;
}
