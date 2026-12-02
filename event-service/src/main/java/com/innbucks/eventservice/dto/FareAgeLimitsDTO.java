package com.innbucks.eventservice.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * An organizer's age limits for the Child and Infant fares (TIC-75). On the
 * event page ({@code fareAgeLimits}) and at {@code /event-organizer/fare-age-limits}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "FareAgeLimits",
        description = "Who counts as an infant on a lap and as a child, for this organizer's Child and Infant "
                + "fares. Shown to buyers; not checked at booking.")
public class FareAgeLimitsDTO {

    @Schema(example = "8f14e45f-ceea-467a-9b0e-1c2d3e4f5a6b", nullable = true,
            description = "The organizer. Only on /event-organizer/fare-age-limits, never on the event page.")
    private UUID organizerUuid;

    @Schema(example = "1", description = "An infant on a lap is aged 0 up to this (inclusive).")
    private int infantMaxAge;

    @Schema(example = "2", description = "A child is aged from this: infantMaxAge + 1.")
    private int childMinAge;

    @Schema(example = "11", description = "A child is aged up to this (inclusive).")
    private int childMaxAge;

    @Schema(example = "false", description = "True while the organizer has not set their own and the "
            + "defaults apply (infant under 2, child 2 to 11).")
    private boolean defaults;

    @Schema(example = "2026-12-02T10:15:00+02:00", nullable = true,
            description = "When the organizer's own limits were last set; absent while the defaults apply. "
                    + "Only on /event-organizer/fare-age-limits.")
    private LocalDateTime updatedAt;

    @Schema(example = "ops@innbucks.co.zw", nullable = true,
            description = "Who set them. InnBucks staff only; absent for the organizer.")
    private String updatedBy;
}
