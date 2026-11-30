package com.innbucks.eventservice.dto.seating;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A map document alone (TIC-33): {@code POST /seating-layouts/validate}, and
 * {@code POST /seating-layouts/{layoutId}/versions} (a new draft; left out, the
 * draft starts from the newest version).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "LayoutContentRequest")
public class LayoutContentRequestDTO {

    @Schema(description = "The map document (schema version 1).")
    private Object content;
}
