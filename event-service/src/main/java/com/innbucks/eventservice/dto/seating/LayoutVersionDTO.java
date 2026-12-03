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
    private java.time.LocalDateTime submittedAt;
    @Schema(description = "Who sent it for review. InnBucks staff only.")
    private String submittedBy;
    private java.time.LocalDateTime decidedAt;
    @Schema(description = "Who approved or rejected it: the staff member's email for InnBucks staff, "
            + "\"InnBucks\" for everyone else.")
    private String decidedBy;
    private String rejectionReason;
    private java.time.LocalDateTime createdAt;
    private java.time.LocalDateTime updatedAt;

    @Schema(description = "The backdrop the map is drawn over (TIC-2); absent when the version has none. "
            + "Points in the map are fractions of this image, 0 to 1 from its top left.")
    private LayoutImageDTO image;

    @Schema(description = "Photos of the view from sections (TIC-145), by section code as the map spells it; "
            + "absent when there are none. Kept beside the map, never inside content, so a map save never "
            + "sends them back.")
    private java.util.Map<String, LayoutImageDTO> viewPhotos;

    @Schema(description = "The map document.")
    private LayoutContent content;
}
