package com.innbucks.eventservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * An organizer's age limits for the Child and Infant fares (V31, TIC-75): an
 * infant is 0 to {@link #infantMaxAge}, a child {@code infantMaxAge + 1} to
 * {@link #childMaxAge}. Shown with the fares, never checked at booking.
 */
@Entity
@Table(name = "organizer_fare_age_limits")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OrganizerFareAgeLimits {

    @Id
    @Column(name = "organizer_uuid")
    private UUID organizerUuid;

    @Column(name = "infant_max_age", nullable = false)
    private short infantMaxAge;

    @Column(name = "child_max_age", nullable = false)
    private short childMaxAge;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    /** The token's name: the organizer's own, or the InnBucks staff member's email. Staff-only on reads. */
    @Column(name = "updated_by", length = 255)
    private String updatedBy;
}
