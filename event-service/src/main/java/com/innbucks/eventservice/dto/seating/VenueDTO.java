package com.innbucks.eventservice.dto.seating;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/** A venue as the API answers it (TIC-33). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "Venue")
public class VenueDTO {

    private UUID venueId;
    private String name;
    private String city;
    private String address;
    private Double latitude;
    private Double longitude;

    @Schema(description = "true for InnBucks' shared catalogue; false for an organizer's own venue. "
            + "Only InnBucks changes a shared venue, and any organizer may add their own layouts to it.")
    private boolean shared;

    @Schema(description = "The organizer who owns it. InnBucks staff only; absent otherwise and on shared venues.")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private UUID ownerOrganizerUuid;

    @Schema(description = "Whether the caller may edit or delete it.")
    private boolean editable;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
