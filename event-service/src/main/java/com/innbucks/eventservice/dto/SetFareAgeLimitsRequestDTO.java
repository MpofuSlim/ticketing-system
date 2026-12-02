package com.innbucks.eventservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** Body of {@code PUT /event-organizer/fare-age-limits}. */
@Data
@Schema(name = "SetFareAgeLimitsRequest")
public class SetFareAgeLimitsRequestDTO {

    @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED,
            description = "Required. An infant on a lap is aged 0 up to this: 0 to 4.")
    @NotNull(message = "infantMaxAge is required")
    @Min(value = 0, message = "infantMaxAge must be 0 to 4")
    @Max(value = 4, message = "infantMaxAge must be 0 to 4")
    private Integer infantMaxAge;

    @Schema(example = "11", requiredMode = Schema.RequiredMode.REQUIRED,
            description = "Required. A child is aged infantMaxAge + 1 up to this: 2 to 17, above infantMaxAge.")
    @NotNull(message = "childMaxAge is required")
    @Min(value = 2, message = "childMaxAge must be 2 to 17")
    @Max(value = 17, message = "childMaxAge must be 2 to 17")
    private Integer childMaxAge;
}
