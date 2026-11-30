package com.innbucks.eventservice.dto.seating;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** {@code PUT /seating-layouts/{layoutId}/versions/{number}} (TIC-33): save a draft. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "SaveDraftRequest")
public class SaveDraftRequestDTO {

    @NotNull(message = "Send the revision you loaded.")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "3",
            description = "The draft's revision as you loaded it. If someone saved it since, the save is a 409.")
    private Long revision;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The whole map document. It replaces the "
            + "draft's map.")
    private Object content;
}
