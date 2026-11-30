package com.innbucks.eventservice.dto.lifecycle;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** {@code POST /events/{id}/cancel} (TIC-58). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "CancelEventRequest")
public class CancelEventRequestDTO {

    @NotBlank(message = "Say why the event is cancelled. The buyers are told.")
    @Size(max = 1000, message = "The reason must be at most 1000 characters")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
            description = "Why the event is cancelled. Sent to every buyer and shown on the event. Plain text, "
                    + "at most 1000 characters.",
            example = "The headline act is ill and the venue cannot offer another date.")
    private String reason;
}
