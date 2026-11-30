package com.innbucks.eventservice.dto.seating;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Send a draft for review (TIC-12). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "SubmitLayoutVersionRequest")
public class SubmitVersionRequestDTO {

    @NotNull(message = "Send the revision you loaded.")
    @Schema(description = "The draft's revision as you last loaded or saved it: what goes for review is "
            + "exactly what you saw.", example = "3", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long revision;
}
