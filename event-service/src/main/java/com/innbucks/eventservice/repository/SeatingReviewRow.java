package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.SeatingLayout;

import java.time.LocalDateTime;
import java.util.UUID;

/** A version waiting for review, with its layout, without its map (TIC-12). */
public record SeatingReviewRow(UUID versionId, UUID layoutId, int number, int sectionCount, int seatCount,
                               int unitCount, int standingCapacity, int totalCapacity,
                               LocalDateTime submittedAt, String submittedBy, String layoutName,
                               SeatingLayout.Kind kind, UUID venueId, UUID ownerOrganizerUuid) {
}
