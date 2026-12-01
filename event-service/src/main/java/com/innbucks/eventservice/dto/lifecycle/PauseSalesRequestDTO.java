package com.innbucks.eventservice.dto.lifecycle;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** POST /events/{id}/pause-sales (TIC-37). The whole body is optional. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "PauseSalesRequest")
public class PauseSalesRequestDTO {

    @Size(max = 500, message = "Keep the reason under 500 characters.")
    @Schema(example = "We are adding more seats. Back on sale soon.", nullable = true,
            description = "Optional. Shown to buyers on the event page while sales are paused. Plain text.")
    private String reason;
}
