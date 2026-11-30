package com.innbucks.eventservice.dto.series;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

/** {@code POST /events/series/{seriesId}/cancel} (TIC-125). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "CancelSeriesRequest")
public class CancelSeriesRequestDTO {

    @NotBlank(message = "Say why the series is cancelled. The buyers are told.")
    @Size(max = 1000, message = "The reason must be at most 1000 characters")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
            description = "Why. Sent to every buyer of every cancelled date and shown on each date. Plain text, "
                    + "at most 1000 characters.",
            example = "The theatre is closing for renovation.")
    private String reason;

    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, example = "2026-12-15",
            description = "Cancel the dates starting on or after this day (the market's local date). Dates before "
                    + "it go ahead. Left out, or a day already past: every date that hasn't started.")
    private LocalDate from;
}
