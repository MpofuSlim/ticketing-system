package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.seating.LayoutContent.Cell;
import com.innbucks.eventservice.seating.LayoutContent.CellType;
import com.innbucks.eventservice.seating.LayoutContent.Deck;
import com.innbucks.eventservice.seating.LayoutContent.SeatFlag;
import com.innbucks.eventservice.seating.LayoutContent.Vehicle;
import com.innbucks.eventservice.seating.LayoutContent.VehicleType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.innbucks.eventservice.seating.LayoutFixtures.bus;
import static com.innbucks.eventservice.seating.LayoutFixtures.cell;
import static com.innbucks.eventservice.seating.LayoutFixtures.doubleDecker;
import static com.innbucks.eventservice.seating.LayoutFixtures.seat;
import static com.innbucks.eventservice.seating.LayoutFixtures.stadium;
import static org.assertj.core.api.Assertions.assertThat;

/** Vehicle layouts (TIC-74): the grid rules, the keys and the counts. */
class VehicleLayoutTest {

    private static Map<String, String> problems(Deck... decks) {
        return LayoutValidator.problems(new LayoutContent(1, null, null,
                new Vehicle(VehicleType.BUS, List.of(decks))));
    }

    private static Deck lower(int rows, int columns, Cell... cells) {
        return new Deck("L", null, rows, columns, List.of(cells));
    }

    @Test
    void aBusAndADoubleDecker_areValid() {
        assertThat(LayoutValidator.problems(bus())).isEmpty();
        assertThat(LayoutValidator.problems(doubleDecker())).isEmpty();
    }

    @Test
    void seatKeys_areDeckAndNumber_asTyped_acrossDecks() {
        assertThat(SeatKeys.all(bus())).containsExactly("L:1", "L:2", "L:3", "L:4", "L:5", "L:6", "L:7", "L:8");
        assertThat(SeatKeys.all(doubleDecker())).containsExactly("L:1", "L:2", "U:3A", "U:4");
    }

    @Test
    void theCounts_takeDecksAsSections_andLeaveCrewSeatsOutOfTheCapacity() {
        LayoutSummary bus = LayoutSummary.of(bus());
        assertThat(bus.sectionCount()).isEqualTo(1);
        assertThat(bus.seatCount()).isEqualTo(8);
        assertThat(bus.totalCapacity()).isEqualTo(7);
        assertThat(bus.unitCount()).isZero();
        assertThat(bus.standingCapacity()).isZero();
        assertThat(LayoutSummary.of(doubleDecker()).sectionCount()).isEqualTo(2);
    }

    @Test
    void aVehicle_hasNoGatesOrSections_andAType() {
        LayoutContent mixed = new LayoutContent(1, stadium().gates(), stadium().sections(),
                new Vehicle(null, bus().vehicle().decks()));
        assertThat(LayoutValidator.problems(mixed))
                .containsEntry("gates", "A vehicle layout has no gates.")
                .containsEntry("sections", "A vehicle layout has decks, not sections.")
                .containsEntry("vehicle.type", "Choose BUS, MINIBUS or COACH.");
    }

    @Test
    void decks_areLForOneDeck_andLAndUForTwo() {
        assertThat(LayoutValidator.problems(new LayoutContent(1, null, null, new Vehicle(VehicleType.BUS, List.of()))))
                .containsEntry("vehicle.decks", "A vehicle has one or two decks.");
        Deck onlyUpper = new Deck("U", null, 1, 1, List.of(seat(1, 1, "1")));
        assertThat(problems(onlyUpper)).containsEntry("vehicle.decks[0].code", "A vehicle with one deck uses L.");
        Deck lower = lower(1, 1, seat(1, 1, "1"));
        Deck lowerAgain = new Deck("L", null, 1, 1, List.of(seat(1, 1, "2")));
        assertThat(problems(lower, lowerAgain))
                .containsEntry("vehicle.decks[1].code", "Another deck already uses this code.");
        Deck lowercase = new Deck("l", null, 1, 1, List.of(seat(1, 1, "1")));
        assertThat(problems(lowercase)).containsEntry("vehicle.decks[0].code",
                "Use L for the lower (or only) deck and U for the upper deck.");
        assertThat(LayoutValidator.problems(new LayoutContent(1, null, null,
                new Vehicle(VehicleType.BUS, List.of(lower, lower, lower)))))
                .containsEntry("vehicle.decks", "A vehicle has one or two decks.");
    }

    @Test
    void theGrid_isBoundedAndEveryCellIsInsideIt_onePerPlace() {
        assertThat(problems(new Deck("L", null, 31, 8, List.of(seat(1, 1, "1")))))
                .containsEntry("vehicle.decks[0].rows", "A deck has between 1 and 30 rows.")
                .containsEntry("vehicle.decks[0].columns", "A deck has between 1 and 7 columns.");
        assertThat(problems(lower(2, 2, seat(3, 1, "1"), seat(1, 3, "2"), seat(1, 1, "3"), seat(1, 1, "4"))))
                .containsEntry("vehicle.decks[0].cells[0].row", "The row must be between 1 and the deck's number of rows.")
                .containsEntry("vehicle.decks[0].cells[1].col",
                        "The column must be between 1 and the deck's number of columns.")
                .containsEntry("vehicle.decks[0].cells[3]", "Another cell is already at row 1, column 1.");
        assertThat(problems(lower(1, 1, seat(1, 1, "1"), seat(1, 1, "2"))))
                .containsEntry("vehicle.decks[0].cells", "A deck has more cells listed than its grid holds.");
    }

    @Test
    void everySeat_hasAValidNumber_uniqueInTheVehicle_ignoringCase() {
        Deck lower = lower(2, 3, seat(1, 1, null), seat(1, 2, "12345"), seat(1, 3, "1A"), seat(2, 1, "1-A"));
        assertThat(problems(lower))
                .containsEntry("vehicle.decks[0].cells[0].number",
                        "The seat number is missing or invalid. Use 1 to 4 letters or digits.")
                .containsEntry("vehicle.decks[0].cells[1].number",
                        "The seat number is missing or invalid. Use 1 to 4 letters or digits.")
                .containsEntry("vehicle.decks[0].cells[3].number",
                        "The seat number is missing or invalid. Use 1 to 4 letters or digits.");
        Deck upper = new Deck("U", null, 1, 1, List.of(seat(1, 1, "1a")));
        assertThat(problems(lower(1, 1, seat(1, 1, "1A")), upper))
                .containsEntry("vehicle.decks[1].cells[0].number", "Another seat already has number 1a.");
    }

    @Test
    void onlyASeat_hasANumberOrFlags_andFlagsAreListedOnce() {
        Cell numberedDoor = new Cell(1, 1, CellType.DOOR, "9", List.of(SeatFlag.CREW));
        Cell twice = seat(1, 2, "1", SeatFlag.CREW, SeatFlag.CREW);
        Cell noType = new Cell(1, 3, null, "2", null);
        assertThat(problems(lower(1, 3, numberedDoor, twice, noType)))
                .containsEntry("vehicle.decks[0].cells[0].number", "Only a seat has a number.")
                .containsEntry("vehicle.decks[0].cells[0].flags", "Only a seat has flags.")
                .containsEntry("vehicle.decks[0].cells[1].flags", "Flag CREW is listed twice.")
                .containsEntry("vehicle.decks[0].cells[2].type",
                        "Choose SEAT, DRIVER, DOOR, STAIRS, TOILET or LUGGAGE.");
    }

    @Test
    void aVehicle_hasAtLeastOneSeat_andAtMost120() {
        assertThat(problems(lower(1, 1, cell(1, 1, CellType.DRIVER))))
                .containsEntry("vehicle.decks", "A vehicle needs at least one seat.");
        List<Cell> lowerSeats = new ArrayList<>();
        List<Cell> upperSeats = new ArrayList<>();
        for (int r = 1; r <= 30; r++) {
            for (int c = 1; c <= 7; c++) {
                if (c == 4) {
                    continue;
                }
                lowerSeats.add(seat(r, c, "L" + (r * 10 + c)));
                upperSeats.add(seat(r, c, "U" + (r * 10 + c)));
            }
        }
        assertThat(problems(new Deck("L", null, 30, 7, lowerSeats), new Deck("U", null, 30, 7, upperSeats)))
                .containsEntry("vehicle.decks", "A vehicle can have at most 120 seats; this one has 360.");
    }

    @Test
    void aVehicleDocument_roundTripsThroughTheStrictCodec() {
        LayoutContent stored = LayoutContentCodec.read(LayoutContentCodec.write(bus()));
        assertThat(stored).isEqualTo(new LayoutContent(1, null, null, bus().vehicle()));
        assertThat(LayoutContentCodec.write(bus())).doesNotContain("\"sections\"").doesNotContain("\"gates\"");
    }
}
