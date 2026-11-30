package com.innbucks.eventservice.dto.seating;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Reject a submitted version (TIC-12). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "RejectLayoutVersionRequest")
public class RejectVersionRequestDTO {

    @NotBlank(message = "Say why it is rejected.")
    @Size(max = 1000, message = "At most 1000 characters.")
    @Schema(description = "Why. Sent to the layout's owner and kept on the version. Plain text.",
            example = "The North Stand has 40 seats on the map but the venue's licence allows 36.",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private String reason;
}
