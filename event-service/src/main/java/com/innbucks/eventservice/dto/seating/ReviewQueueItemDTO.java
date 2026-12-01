package com.innbucks.eventservice.dto.seating;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.innbucks.eventservice.entity.SeatingLayout;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/** A version waiting for InnBucks review (TIC-12). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "LayoutReviewQueueItem")
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ReviewQueueItemDTO {

    private UUID layoutId;
    private String layoutName;
    private SeatingLayout.Kind kind;
    private UUID venueId;
    private String venueName;
    @Schema(description = "True for InnBucks' shared catalogue (no organizer).")
    private Boolean shared;
    private UUID ownerOrganizerUuid;
    @Schema(description = "The organizer's business name, when user-service answered.")
    private String organizerName;
    private UUID versionId;
    private Integer number;
    private Integer sectionCount;
    private Integer seatCount;
    private Integer unitCount;
    private Integer standingCapacity;
    private Integer totalCapacity;
    private LocalDateTime submittedAt;
    private String submittedBy;
}
