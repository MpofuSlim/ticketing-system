package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.seating.LayoutContent.Row;
import com.innbucks.eventservice.seating.LayoutContent.Section;
import com.innbucks.eventservice.seating.LayoutContent.SectionType;
import com.innbucks.eventservice.seating.LayoutContent.Unit;

/**
 * The counts stored beside a version's document
 * ({@code seating_layout_versions.section_count} and the rest), so a list of
 * layouts never parses a document. Taken from a VALID layout.
 *
 * @param seatCount        every seat, crew seats included
 * @param unitCount        every unit (table, box, berth)
 * @param standingCapacity the capacities of the standing sections
 * @param totalCapacity    every section's approved capacity, added up
 */
public record LayoutSummary(int sectionCount, int seatCount, int unitCount, int standingCapacity, int totalCapacity) {

    public static LayoutSummary of(LayoutContent content) {
        int sections = 0;
        int seats = 0;
        int units = 0;
        int standing = 0;
        int total = 0;
        if (content.sections() != null) {
            for (Section section : content.sections()) {
                sections++;
                total += section.capacity();
                if (section.type() == SectionType.STANDING) {
                    standing += section.capacity();
                }
                if (section.rows() != null) {
                    for (Row row : section.rows()) {
                        seats += SeatKeys.seatNumbers(row).size();
                    }
                }
                if (section.units() != null) {
                    for (Unit ignored : section.units()) {
                        units++;
                    }
                }
            }
        }
        return new LayoutSummary(sections, seats, units, standing, total);
    }
}
