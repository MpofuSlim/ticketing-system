package com.innbucks.eventservice.dto.seating;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** {@code POST /seating-layouts/validate} (TIC-33): a valid map's counts. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "LayoutCheck")
public class LayoutCheckDTO {
    private int sectionCount;
    private int seatCount;
    private int unitCount;
    private int standingCapacity;
    private int totalCapacity;
}
