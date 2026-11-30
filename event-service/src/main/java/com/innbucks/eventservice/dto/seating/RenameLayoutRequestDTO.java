package com.innbucks.eventservice.dto.seating;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** {@code PATCH /seating-layouts/{layoutId}} (TIC-33). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "RenameLayoutRequest")
public class RenameLayoutRequestDTO {

    @NotBlank(message = "Give the layout a name.")
    @Size(max = 120, message = "Use at most 120 characters.")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "Football, 2027 season")
    private String name;
}
