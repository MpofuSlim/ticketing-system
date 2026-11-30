package com.innbucks.eventservice.dto.seating;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** {@code POST /venues} and {@code PUT /venues/{venueId}} (TIC-33). A PUT replaces every field. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "VenueRequest")
public class VenueRequestDTO {

    @NotBlank(message = "Give the venue a name.")
    @Size(max = 200, message = "Use at most 200 characters.")
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "National Sports Stadium")
    private String name;

    @Size(max = 100, message = "Use at most 100 characters.")
    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, example = "Harare")
    private String city;

    @Size(max = 300, message = "Use at most 300 characters.")
    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, example = "Bindura Road, Harare")
    private String address;

    @DecimalMin(value = "-90", message = "A latitude is between -90 and 90.")
    @DecimalMax(value = "90", message = "A latitude is between -90 and 90.")
    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, example = "-17.8214",
            description = "Send with longitude, or neither.")
    private Double latitude;

    @DecimalMin(value = "-180", message = "A longitude is between -180 and 180.")
    @DecimalMax(value = "180", message = "A longitude is between -180 and 180.")
    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, example = "31.0890",
            description = "Send with latitude, or neither.")
    private Double longitude;
}
