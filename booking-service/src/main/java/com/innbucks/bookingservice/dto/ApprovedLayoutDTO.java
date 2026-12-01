package com.innbucks.bookingservice.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.innbucks.bookingservice.seating.SeatingMapContent;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/**
 * An approved seating layout version as event-service's public
 * {@code GET /seating-layouts/approved/{versionId}} serves it (TIC-6). Only
 * what a seating plan needs; everything else is ignored.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class ApprovedLayoutDTO {

    private UUID versionId;
    private String status;
    private Integer schemaVersion;
    private SeatingMapContent content;
}
