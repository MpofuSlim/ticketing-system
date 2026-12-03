package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.SeatingLayoutVersion;

import java.time.LocalDateTime;
import java.util.UUID;

/** A version without its document. */
public record SeatingLayoutVersionRow(UUID versionId, UUID layoutId, int number, SeatingLayoutVersion.Status status,
                  Long revision, int schemaVersion, int sectionCount, int seatCount, int unitCount,
                  int standingCapacity, int totalCapacity, LocalDateTime submittedAt, String submittedBy,
                  LocalDateTime decidedAt, String decidedBy, String rejectionReason, LocalDateTime createdAt,
                  LocalDateTime updatedAt, String imageKey, Integer imageWidth, Integer imageHeight) {

    public static SeatingLayoutVersionRow of(SeatingLayoutVersion v) {
        return new SeatingLayoutVersionRow(v.getVersionId(), v.getLayoutId(), v.getNumber(), v.getStatus(),
                v.getRevision(), v.getSchemaVersion(), v.getSectionCount(), v.getSeatCount(),
                v.getUnitCount(), v.getStandingCapacity(), v.getTotalCapacity(), v.getSubmittedAt(),
                v.getSubmittedBy(), v.getDecidedAt(), v.getDecidedBy(), v.getRejectionReason(), v.getCreatedAt(), v.getUpdatedAt(),
                v.getImageKey(), v.getImageWidth(), v.getImageHeight());
    }
}
