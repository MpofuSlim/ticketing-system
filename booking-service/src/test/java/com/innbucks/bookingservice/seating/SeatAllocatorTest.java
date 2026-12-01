package com.innbucks.bookingservice.seating;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Best available on a seating plan (TIC-40): together where it can, in plan order, sections first. */
class SeatAllocatorTest {

    private final UUID general = UUID.randomUUID();
    private final UUID vip = UUID.randomUUID();
    private final UUID rowsBlock = UUID.randomUUID();
    private final UUID otherRows = UUID.randomUUID();
    private final UUID standing = UUID.randomUUID();

    private static List<String> row(String section, String row, int... numbers) {
        return Arrays.stream(numbers).mapToObj(n -> section + ":" + row + ":" + n).toList();
    }

    private static List<String> keys(SeatAllocator.Placement[] placed) {
        return Arrays.stream(placed).map(SeatAllocator.Placement::placeKey).toList();
    }

    private static List<SeatAllocator.Want> wants(UUID category, String section, int n) {
        return java.util.stream.IntStream.range(0, n)
                .mapToObj(i -> new SeatAllocator.Want(i, category, section)).toList();
    }

    @Test
    void aGroup_sitsTogether_skippingARowWithNoRunLongEnough() {
        SeatAllocator.Stock stock = SeatAllocator.Stock.seats(rowsBlock, general, "N1",
                List.of(row("N1", "A", 1, 2, 3, 4, 6), row("N1", "B", 1, 3, 5, 9)),
                Set.of("N1:A:2", "N1:A:4"));

        SeatAllocator.Placement[] placed = SeatAllocator.allocate(wants(general, null, 3), List.of(stock));

        assertThat(keys(placed)).containsExactly("N1:B:1", "N1:B:3", "N1:B:5");
        assertThat(stock.free()).isEqualTo(3 + 4 - 3);
    }

    @Test
    void noRunLongEnough_takesTheFirstFreeSeatsOfOneBlock_thenSpreads() {
        SeatAllocator.Stock first = SeatAllocator.Stock.seats(rowsBlock, general, "N1",
                List.of(row("N1", "A", 1, 2, 3)), Set.of("N1:A:2"));
        SeatAllocator.Stock second = SeatAllocator.Stock.seats(otherRows, general, "N2",
                List.of(row("N2", "A", 1, 2, 3)), Set.of("N2:A:2"));

        assertThat(keys(SeatAllocator.allocate(wants(general, null, 2), List.of(first, second))))
                .as("one block that holds both, not side by side")
                .containsExactly("N1:A:1", "N1:A:3");

        SeatAllocator.Stock third = SeatAllocator.Stock.seats(rowsBlock, general, "N1",
                List.of(row("N1", "A", 1, 2, 3)), Set.of("N1:A:2"));
        SeatAllocator.Stock fourth = SeatAllocator.Stock.seats(otherRows, general, "N2",
                List.of(row("N2", "A", 1, 2, 3)), Set.of("N2:A:2"));
        assertThat(keys(SeatAllocator.allocate(wants(general, null, 3), List.of(third, fourth))))
                .as("no block holds all three: spread in plan order")
                .containsExactly("N1:A:1", "N1:A:3", "N2:A:1");
    }

    @Test
    void aCountBlock_takesTheGroupWhenItHasRoom_andNamesNoSeat() {
        SeatAllocator.Stock count = SeatAllocator.Stock.count(standing, general, "F", 2);

        SeatAllocator.Placement[] placed = SeatAllocator.allocate(wants(general, null, 2), List.of(count));

        assertThat(placed).extracting(SeatAllocator.Placement::blockId).containsOnly(standing);
        assertThat(keys(placed)).containsOnlyNulls();
        assertThat(count.free()).isZero();
    }

    @Test
    void aSectionGroup_isPlacedBeforeAnAnywhereGroup_soItsSeatsAreNotTaken() {
        SeatAllocator.Stock n1 = SeatAllocator.Stock.seats(rowsBlock, general, "N1",
                List.of(row("N1", "A", 1, 2)), Set.of());
        SeatAllocator.Stock n2 = SeatAllocator.Stock.seats(otherRows, general, "N2",
                List.of(row("N2", "A", 1, 2)), Set.of());
        List<SeatAllocator.Want> asked = List.of(
                new SeatAllocator.Want(0, general, null),
                new SeatAllocator.Want(1, general, null),
                new SeatAllocator.Want(2, general, "n1"),
                new SeatAllocator.Want(3, general, "N1"));

        SeatAllocator.Placement[] placed = SeatAllocator.allocate(asked, List.of(n1, n2));

        assertThat(keys(placed)).containsExactly("N2:A:1", "N2:A:2", "N1:A:1", "N1:A:2");
    }

    @Test
    void notEnoughPlaces_isSoldOut_namingTheSectionWhenOneWasAsked() {
        SeatAllocator.Stock n1 = SeatAllocator.Stock.seats(rowsBlock, general, "N1",
                List.of(row("N1", "A", 1, 2)), Set.of("N1:A:1"));

        assertThatThrownBy(() -> SeatAllocator.allocate(wants(general, "N1", 2), List.of(n1)))
                .isInstanceOfSatisfying(SeatAllocator.SoldOut.class, e -> {
                    assertThat(e.categoryId()).isEqualTo(general);
                    assertThat(e.sectionCode()).isEqualTo("N1");
                });
        assertThatThrownBy(() -> SeatAllocator.allocate(wants(general, null, 2), List.of(n1)))
                .isInstanceOfSatisfying(SeatAllocator.SoldOut.class, e -> assertThat(e.sectionCode()).isNull());
    }

    @Test
    void aTicketType_onlyTakesItsOwnBlocks() {
        SeatAllocator.Stock vipUnits = SeatAllocator.Stock.seats(rowsBlock, vip, "VIP",
                List.of(List.of("VIP:T1", "VIP:T2")), Set.of());
        SeatAllocator.Stock generalCount = SeatAllocator.Stock.count(standing, general, "F", 100);

        SeatAllocator.Placement[] placed = SeatAllocator.allocate(List.of(
                new SeatAllocator.Want(0, general, null),
                new SeatAllocator.Want(1, vip, null)), List.of(vipUnits, generalCount));

        assertThat(placed[0].blockId()).isEqualTo(standing);
        assertThat(placed[1].placeKey()).isEqualTo("VIP:T1");
        assertThatThrownBy(() -> SeatAllocator.allocate(wants(vip, null, 3), List.of(vipUnits, generalCount)))
                .isInstanceOf(SeatAllocator.SoldOut.class);
    }

    @Test
    void aNamedSeat_isTakenExactly_andTheRestOfTheGroupPlacesAroundIt() {
        SeatAllocator.Stock n1 = SeatAllocator.Stock.seats(rowsBlock, general, "N1",
                List.of(row("N1", "A", 1, 2, 3, 4, 6)), Set.of());

        SeatAllocator.Placement[] placed = SeatAllocator.allocate(List.of(
                new SeatAllocator.Want(0, general, null),
                new SeatAllocator.Want(1, general, null, "N1:A:2"),
                new SeatAllocator.Want(2, general, null)), List.of(n1));

        assertThat(keys(placed)).containsExactly("N1:A:3", "N1:A:2", "N1:A:4");
    }

    @Test
    void aNamedSeatSomeoneHolds_refusesTheBooking_withFreeSeatsNearbyNearestFirst() {
        SeatAllocator.Stock n1 = SeatAllocator.Stock.seats(rowsBlock, general, "N1",
                List.of(row("N1", "A", 1, 2, 3, 4, 6, 7, 8), row("N1", "B", 1, 3, 5)),
                Set.of("N1:A:4", "N1:A:3"));

        assertThatThrownBy(() -> SeatAllocator.allocate(List.of(
                        new SeatAllocator.Want(0, general, null, "N1:A:4"),
                        new SeatAllocator.Want(1, general, null, "N1:A:6")), List.of(n1)))
                .isInstanceOfSatisfying(SeatAllocator.SeatTaken.class, e -> {
                    assertThat(e.taken()).containsExactly("N1:A:4");
                    assertThat(e.nearby()).as("same row nearest first, the request's own seat left out, then row B")
                            .containsExactly("N1:A:2", "N1:A:1", "N1:A:7", "N1:A:8", "N1:B:3");
                });
    }

    @Test
    void aNamedSeatOutsideItsTypesBlocks_isRefusedAsGone() {
        SeatAllocator.Stock vipUnits = SeatAllocator.Stock.seats(rowsBlock, vip, "VIP",
                List.of(List.of("VIP:T1", "VIP:T2")), Set.of("VIP:T1"));

        assertThatThrownBy(() -> SeatAllocator.allocate(List.of(
                        new SeatAllocator.Want(0, general, null, "VIP:T2")), List.of(vipUnits)))
                .isInstanceOfSatisfying(SeatAllocator.SeatTaken.class,
                        e -> assertThat(e.taken()).containsExactly("VIP:T2"));
        assertThatThrownBy(() -> SeatAllocator.allocate(List.of(
                        new SeatAllocator.Want(0, vip, null, "VIP:T1")), List.of(vipUnits)))
                .isInstanceOfSatisfying(SeatAllocator.SeatTaken.class,
                        e -> assertThat(e.nearby()).containsExactly("VIP:T2"));
    }

    @Test
    void aGroup_isNeverSeatedAcrossAnAisle_asTogether() {
        // Row 1 is two runs, 1-3 and 4-6, with an aisle between; row 2 has four in one run.
        SeatAllocator.Stock bay = SeatAllocator.Stock.seats(rowsBlock, general, "B12",
                List.of(row("B12", "1", 1, 2, 3), row("B12", "1", 4, 5, 6), row("B12", "2", 1, 2, 3, 4)),
                Set.of());

        assertThat(keys(SeatAllocator.allocate(wants(general, null, 4), List.of(bay))))
                .as("seats 3 and 4 of row 1 are across the aisle, so row 2 seats the four together")
                .containsExactly("B12:2:1", "B12:2:2", "B12:2:3", "B12:2:4");
    }

    @Test
    void nearby_offersTheSameSideOfTheAisleFirst() {
        SeatAllocator.Stock bay = SeatAllocator.Stock.seats(rowsBlock, general, "B12",
                List.of(row("B12", "1", 1, 2, 3, 4), row("B12", "1", 5, 6, 7, 8), row("B12", "2", 4)),
                Set.of("B12:1:4"));

        assertThatThrownBy(() -> SeatAllocator.allocate(List.of(
                        new SeatAllocator.Want(0, general, null, "B12:1:4")), List.of(bay)))
                .isInstanceOfSatisfying(SeatAllocator.SeatTaken.class, e -> assertThat(e.nearby())
                        .as("seat 5 is one seat away but across the aisle: after the same side's seats")
                        .containsExactly("B12:1:3", "B12:1:2", "B12:1:1", "B12:1:5", "B12:1:6"));
    }
}
