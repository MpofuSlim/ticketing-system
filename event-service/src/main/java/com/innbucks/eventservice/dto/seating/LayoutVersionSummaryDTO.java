package com.innbucks.eventservice.dto.seating;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.innbucks.eventservice.entity.SeatingLayoutVersion;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/** One version of a layout, without its map (TIC-33). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "LayoutVersionSummary")
@JsonInclude(JsonInclude.Include.NON_NULL)
public class LayoutVersionSummaryDTO {

    private UUID versionId;
    @Schema(example = "1")
    private Integer number;
    @Schema(description = "DRAFT (being worked on), SUBMITTED (waiting for InnBucks review), APPROVED (frozen for "
            + "good; what an event's seating plan uses) or REJECTED (with a reason).")
    private SeatingLayoutVersion.Status status;
    @Schema(description = "Send it back when you save the draft.", example = "0")
    private Long revision;
    private Integer sectionCount;
    private Integer seatCount;
    private Integer unitCount;
    private Integer standingCapacity;
    private Integer totalCapacity;
    private LocalDateTime submittedAt;
    @Schema(description = "Who sent it for review. InnBucks staff only.", example = "events@organizer.example")
    private String submittedBy;
    @Schema(description = "When it was approved or rejected.")
    private LocalDateTime decidedAt;
    @Schema(description = "Who approved or rejected it: the staff member's email for InnBucks staff, "
            + "\"InnBucks\" for everyone else.", example = "InnBucks")
    private String decidedBy;
    private String rejectionReason;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @Schema(description = "The version's backdrop image (TIC-2); absent when it has none.")
    private LayoutImageDTO image;
}
