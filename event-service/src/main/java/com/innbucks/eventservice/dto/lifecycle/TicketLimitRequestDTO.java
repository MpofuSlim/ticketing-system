package com.innbucks.eventservice.dto.lifecycle;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** PUT /events/{id}/ticket-limit (TIC-53). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "TicketLimitRequest")
public class TicketLimitRequestDTO {

    @Min(value = 1, message = "The limit must be at least 1 ticket.")
    @Max(value = 100, message = "The limit can be at most 100 tickets.")
    @Schema(example = "4", nullable = true,
            description = "Optional. The most tickets one buyer may hold or buy for this event, counted by phone "
                    + "number and, when given, email, paid and unpaid together. 1 to 100. Null or absent removes "
                    + "the limit.")
    private Integer maxTicketsPerPhone;
}
