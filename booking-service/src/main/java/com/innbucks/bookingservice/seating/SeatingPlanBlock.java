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
import lombok.Setter;

import java.util.List;
import java.util.UUID;

/**
 * One block of a seating plan (TIC-6, V38): a ticket type sold on part of
 * one section. A changed plan keeps a block the request names by id and
 * updates it in place (TIC-36), so its stock and claims stay with it.
 */
@Entity
@Table(name = "seating_plan_blocks")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatingPlanBlock {

    @Id
    private UUID id;

    @Column(name = "plan_id", nullable = false, updatable = false)
    private UUID planId;

    @Column(nullable = false)
    private int position;

    @Column(name = "category_id", nullable = false)
    private UUID categoryId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PlanBlockKind kind;

    @Column(name = "section_code", nullable = false, length = 40)
    private String sectionCode;

    /** ROWS: row labels, SEATS: seat keys, UNITS: unit codes; null for SECTION. */
    @Convert(converter = PlacesConverter.class)
    @Column(columnDefinition = "TEXT")
    private List<String> places;

    @Enumerated(EnumType.STRING)
    @Column(name = "sell_mode", nullable = false, length = 16)
    private SellMode sellMode;

    /** A BY_COUNT block's places; null for every other block. */
    @Column
    private Integer capacity;

    @Column(name = "place_count", nullable = false)
    private int placeCount;

    /** A standing zone's name (TIC-141, V48), e.g. "Golden Circle"; null when none. Display only. */
    @Column(name = "zone_name", length = 100)
    private String zoneName;

    /** A standing zone's outline, inside its section (TIC-141, V48); null when none. Display only. */
    @Convert(converter = com.innbucks.bookingservice.entity.ZoneShapeConverter.class)
    @Column(name = "zone_shape", columnDefinition = "TEXT")
    private List<SeatingMapContent.Point> zoneShape;

    public boolean isCountBlock() {
        return sellMode == SellMode.BY_COUNT;
    }
}
