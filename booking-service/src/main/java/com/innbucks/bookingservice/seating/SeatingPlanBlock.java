package com.innbucks.bookingservice.seating;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

/**
 * One block of a seating plan (TIC-6, V38): a ticket type sold on part of
 * one section. Written once with its plan and never edited; a changed plan
 * replaces its blocks.
 */
@Entity
@Table(name = "seating_plan_blocks")
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatingPlanBlock {

    @Id
    private UUID id;

    @Column(name = "plan_id", nullable = false, updatable = false)
    private UUID planId;

    @Column(nullable = false, updatable = false)
    private int position;

    @Column(name = "category_id", nullable = false, updatable = false)
    private UUID categoryId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private PlanBlockKind kind;

    @Column(name = "section_code", nullable = false, updatable = false, length = 40)
    private String sectionCode;

    /** ROWS: row labels, SEATS: seat keys, UNITS: unit codes; null for SECTION. */
    @Convert(converter = PlacesConverter.class)
    @Column(updatable = false, columnDefinition = "TEXT")
    private List<String> places;

    /** A count block's places (standing); null for every other block. */
    @Column(updatable = false)
    private Integer capacity;

    @Column(name = "place_count", nullable = false, updatable = false)
    private int placeCount;

    public boolean isCountBlock() {
        return capacity != null;
    }
}
