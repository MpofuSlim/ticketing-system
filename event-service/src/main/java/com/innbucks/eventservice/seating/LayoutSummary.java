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
 * <p>A vehicle (TIC-74) counts its decks as sections, every seat in
 * {@code seatCount}, and only the seats that can be sold (not crew) in
 * {@code totalCapacity}.
 *
 * @param seatCount        every seat, crew seats included
 * @param unitCount        every unit (table, box, berth)
 * @param standingCapacity the capacities of the standing sections
 * @param totalCapacity    every section's approved capacity, added up; for a vehicle, its seats less crew seats
 */
public record LayoutSummary(int sectionCount, int seatCount, int unitCount, int standingCapacity, int totalCapacity) {

    public static LayoutSummary of(LayoutContent content) {
        int sections = 0;
        int seats = 0;
        int units = 0;
        int standing = 0;
        int total = 0;
        if (content.vehicle() != null && content.vehicle().decks() != null) {
            for (LayoutContent.Deck deck : content.vehicle().decks()) {
                sections++;
                for (LayoutContent.Cell cell : deck.cells()) {
                    if (cell.type() == LayoutContent.CellType.SEAT) {
                        seats++;
                        if (cell.flags() == null || !cell.flags().contains(LayoutContent.SeatFlag.CREW)) {
                            total++;
                        }
                    }
                }
            }
        }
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
