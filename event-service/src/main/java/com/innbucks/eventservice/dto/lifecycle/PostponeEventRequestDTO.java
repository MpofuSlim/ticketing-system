package com.innbucks.eventservice.dto.lifecycle;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** {@code POST /events/{id}/postpone} (TIC-58). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "PostponeEventRequest")
public class PostponeEventRequestDTO {

    @NotNull(message = "Give the new start date and time")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "2026-12-19T19:00:00",
            description = "The new start, the market's local time as the organizer types it (like PUT /events/{id}).")
    private LocalDateTime startDateTime;

    @NotNull(message = "Give the new end date and time")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "2026-12-19T23:00:00",
            description = "The new end, market-local. Must be after the new start.")
    private LocalDateTime endDateTime;

    @NotNull(message = "Say how many days buyers have to ask for a refund (0 for none)")
    @Min(value = 0, message = "The refund window cannot be negative")
    @Max(value = 365, message = "The refund window can be at most 365 days")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "14",
            description = "How many days, from now, a buyer who bought before the postponement may ask for their "
                    + "money back. 0 = no refunds. The window never runs past the new start.")
    private Integer refundWindowDays;

    @Size(max = 1000, message = "The reason must be at most 1000 characters")
    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, example = "The venue flooded. Same line-up, same seats.",
            description = "Why the event moved. Sent to every buyer when given. Plain text, at most 1000 characters.")
    private String reason;
}
