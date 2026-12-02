package com.innbucks.seatservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** Body of {@code PUT /seat-categories/{id}/fares}: the whole list, in display order. */
@Data
@Schema(name = "FaresRequest",
        description = "The category's full list of fares, in the order to show them. Replaces the current list; "
                + "an empty list removes them all.")
public class FaresRequestDTO {

    public static final int MAX_FARES = 4;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "fares is required (send [] to remove them all)")
    @Size(max = MAX_FARES, message = "At most 4 fares per category: one of each type.")
    private List<FareRequestDTO> fares;
}
