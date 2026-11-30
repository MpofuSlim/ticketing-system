package com.innbucks.eventservice.dto.seating;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.innbucks.eventservice.entity.SeatingLayout;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** A layout and where its versions stand (TIC-33). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "Layout")
@JsonInclude(JsonInclude.Include.NON_NULL)
public class LayoutDTO {

    private UUID layoutId;
    private SeatingLayout.Kind kind;
    private UUID venueId;
    private String venueName;
    private String name;

    @Schema(description = "true for InnBucks' shared catalogue.")
    private Boolean shared;

    @Schema(description = "InnBucks staff only.")
    private UUID ownerOrganizerUuid;

    @Schema(description = "Whether the caller may rename it, edit its drafts or delete it.")
    private Boolean editable;

    @Schema(description = "The version this layout was copied from, if any.")
    private UUID copiedFromVersionId;

    @Schema(description = "The newest approved version: what a new seating plan would use. Absent until one is "
            + "approved.")
    private LayoutVersionSummaryDTO latestApproved;

    @Schema(description = "The version being worked on (a DRAFT, or one SUBMITTED for review), if any. At most one.")
    private LayoutVersionSummaryDTO openVersion;

    @Schema(description = "Every version the caller may see, newest first. Only on GET /seating-layouts/{layoutId} "
            + "and the writes; absent from lists.")
    private List<LayoutVersionSummaryDTO> versions;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
