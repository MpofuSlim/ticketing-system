package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.seating.LayoutContent.Numbering;
import com.innbucks.eventservice.seating.LayoutContent.Row;
import com.innbucks.eventservice.seating.LayoutContent.Section;
import com.innbucks.eventservice.seating.LayoutContent.Unit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The stable key of every seat and unit in a layout (TIC-1).
 *
 * <p>A seat is {@code <section>:<row>:<number>} ({@code N1:A:12}) and a unit
 * {@code <section>:<unit>} ({@code VIP:T4}). Keys are built from the codes the
 * organizer chose, never from positions in a list, so reordering rows or
 * sections never changes a seat's key. Seating plans (TIC-6) and tickets name
 * a seat by this key, and an approved version never changes, so a key printed
 * on a ticket always means the same seat.
 *
 * <p>A vehicle seat (TIC-74) is {@code <deck>:<number>} ({@code L:12}), the
 * number exactly as the operator typed it.
 *
 * <p>Codes are unique case-insensitively ({@link LayoutValidator}), so two keys
 * never differ only in letter case.
 */
public final class SeatKeys {

    public static final char SEPARATOR = ':';

    private SeatKeys() {
    }

    public static String seat(String sectionCode, String rowLabel, int number) {
        return sectionCode + SEPARATOR + rowLabel + SEPARATOR + number;
    }

    public static String unit(String sectionCode, String unitCode) {
        return sectionCode + SEPARATOR + unitCode;
    }

    /** A vehicle seat (TIC-74): {@code L:12}. */
    public static String vehicleSeat(String deckCode, String number) {
        return deckCode + SEPARATOR + number;
    }

    /**
     * The seat numbers a row has, in order: {@code seatFrom} to {@code seatTo}
     * by its numbering rule, minus the removed seats. Assumes a valid row.
     */
    public static List<Integer> seatNumbers(Row row) {
        Numbering numbering = row.numbering() == null ? Numbering.CONSECUTIVE : row.numbering();
        int step = numbering == Numbering.CONSECUTIVE ? 1 : 2;
        Set<Integer> removed = row.removedSeats() == null ? Set.of() : new HashSet<>(row.removedSeats());
        List<Integer> numbers = new ArrayList<>();
        for (int n = row.seatFrom(); n <= row.seatTo(); n += step) {
            if (!removed.contains(n)) {
                numbers.add(n);
            }
        }
        return numbers;
    }

    /** Every seat and unit key of a valid layout, section by section. */
    public static void forEach(LayoutContent content, Consumer<String> keys) {
        if (content.vehicle() != null && content.vehicle().decks() != null) {
            for (LayoutContent.Deck deck : content.vehicle().decks()) {
                for (LayoutContent.Cell cell : deck.cells()) {
                    if (cell.type() == LayoutContent.CellType.SEAT) {
                        keys.accept(vehicleSeat(deck.code(), cell.number()));
                    }
                }
            }
        }
        if (content.sections() == null) {
            return;
        }
        for (Section section : content.sections()) {
            if (section.rows() != null) {
                for (Row row : section.rows()) {
                    for (int n : seatNumbers(row)) {
                        keys.accept(seat(section.code(), row.label(), n));
                    }
                }
            }
            if (section.units() != null) {
                for (Unit unit : section.units()) {
                    keys.accept(unit(section.code(), unit.code()));
                }
            }
        }
    }

    public static List<String> all(LayoutContent content) {
        List<String> keys = new ArrayList<>();
        forEach(content, keys::add);
        return keys;
    }
}
