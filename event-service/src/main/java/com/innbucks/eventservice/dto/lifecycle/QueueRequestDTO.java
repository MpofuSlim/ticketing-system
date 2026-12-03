package com.innbucks.eventservice.dto.lifecycle;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** PUT /events/{id}/queue (TIC-52). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "QueueRequest")
public class QueueRequestDTO {

    @Min(value = 1, message = "The queue must let at least 1 person through a minute.")
    @Max(value = 100000, message = "The queue can let at most 100000 people through a minute.")
    @Schema(example = "300", nullable = true,
            description = "Optional. How many people the queue lets through a minute, 1 to 100000. Null or "
                    + "absent switches the queue off.")
    private Integer admitPerMinute;
}
