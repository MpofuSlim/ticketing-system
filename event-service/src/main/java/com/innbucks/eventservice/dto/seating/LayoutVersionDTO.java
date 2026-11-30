package com.innbucks.eventservice.dto.seating;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.innbucks.eventservice.seating.LayoutContent;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/** One version with its map (TIC-33). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "LayoutVersion")
@JsonInclude(JsonInclude.Include.NON_NULL)
public class LayoutVersionDTO {

    private UUID layoutId;
    private UUID versionId;
    private Integer number;
    private com.innbucks.eventservice.entity.SeatingLayoutVersion.Status status;
    private Long revision;
    private Integer schemaVersion;
    private Integer sectionCount;
    private Integer seatCount;
    private Integer unitCount;
    private Integer standingCapacity;
    private Integer totalCapacity;
    private java.time.LocalDateTime decidedAt;
    private String rejectionReason;
    private java.time.LocalDateTime createdAt;
    private java.time.LocalDateTime updatedAt;

    @Schema(description = "The map document.")
    private LayoutContent content;
}
