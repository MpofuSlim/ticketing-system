package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.exception.ApiProblemException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * Selling on a vehicle's seat grid (TIC-74): decks as sections, seat keys
 * {@code L:12}, "together" meaning neighbouring columns in one grid row, and the
 * label printed on the ticket.
 */
class VehicleSeatingTest {

    private static final UUID VERSION = UUID.fromString("1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f");
    private static final UUID ADULT = UUID.randomUUID();
    private static final UUID FRONT = UUID.randomUUID();

    private static SeatingMapContent.Cell seat(int row, int col, String number, String... flags) {
        return new SeatingMapContent.Cell(row, col, "SEAT", number, flags.length == 0 ? null : List.of(flags));
    }

    private static SeatingMapContent.Cell other(int row, int col, String type) {
        return new SeatingMapContent.Cell(row, col, type, null, null);
    }

    /**
     * A 2+2 minibus with the aisle in column 3: row 1 the driver and the door,
     * row 2 seats 1, 2 | 3, 4; row 3 seats 5, 6 | 7 and 8 (crew); row 4 seats
     * 9A, 10, 11, 12 across the back (no aisle). Cells are listed out of order on
     * purpose: the grid, not the list, decides the order.
     */
    static SeatingMapContent minibus() {
        return new SeatingMapContent(1, null, null, new SeatingMapContent.Vehicle("MINIBUS", List.of(
                new SeatingMapContent.Deck("L", "Lower deck", 4, 5, List.of(
                        seat(2, 4, "3"), other(1, 1, "DRIVER"), other(1, 5, "DOOR"),
                        seat(2, 1, "1", "PRIORITY"), seat(2, 2, "2"), seat(2, 5, "4"),
                        seat(3, 1, "5"), seat(3, 2, "6"), seat(3, 4, "7"), seat(3, 5, "8", "CREW"),
                        seat(4, 1, "9A"), seat(4, 2, "10"), seat(4, 3, "11"), seat(4, 4, "12"))))));
    }

    /** Lower deck seats 1 and 2; upper deck seats 3 and 4. */
    static SeatingMapContent doubleDecker() {
        return new SeatingMapContent(1, null, null, new SeatingMapContent.Vehicle("BUS", List.of(
                new SeatingMapContent.Deck("L", null, 1, 2, List.of(seat(1, 1, "1"), seat(1, 2, "2"))),
                new SeatingMapContent.Deck("U", null, 1, 2, List.of(seat(1, 1, "3"), seat(1, 2, "4"))))));
    }

    private static SeatingMap map() {
        return SeatingMap.of(VERSION, minibus());
    }

    private static SeatingPlanBlock block(PlanBlockKind kind, List<String> places) {
        return SeatingPlanBlock.builder().id(UUID.randomUUID()).categoryId(ADULT).kind(kind).sectionCode("L")
                .places(places).sellMode(SellMode.BY_SEAT).build();
    }

    private static List<SeatAllocator.Want> wants(int n) {
        return java.util.stream.IntStream.range(0, n).mapToObj(i -> new SeatAllocator.Want(i, ADULT, null)).toList();
    }

    @Test
    void aDeck_isASection_ofItsSellableSeats_inGridOrder() {
        SeatingMap map = map();
        assertThat(map.isVehicle()).isTrue();
        SeatingMap.Section deck = map.section("l");
        assertThat(deck.type()).isEqualTo(SeatingMap.SectionType.DECK);
        assertThat(deck.code()).isEqualTo("L");
        assertThat(deck.capacity()).as("eleven seats, less the crew seat").isEqualTo(11);
        assertThat(deck.sellableDeckKeys())
                .containsExactly("L:1", "L:2", "L:3", "L:4", "L:5", "L:6", "L:7", "L:9A", "L:10", "L:11", "L:12");
        assertThat(deck.deckSeat("9a").number()).isEqualTo("9A");
        assertThat(deck.deckSeat("8").crew()).isTrue();
        assertThat(map.gatesOf("L")).isEmpty();
        assertThat(SeatingMaps.map().isVehicle()).isFalse();
    }

    @Test
    void theLabel_isTheSeat_andNamesTheDeckOnlyOnATwoDeckVehicle() {
        assertThat(map().placeLabel("L", "L:12")).isEqualTo("Seat 12");
        assertThat(map().placeLabel("L", null)).isEqualTo("Any seat");
        SeatingMap twoDecks = SeatingMap.of(VERSION, doubleDecker());
        assertThat(twoDecks.placeLabel("U", "U:3")).isEqualTo("Upper deck, Seat 3");
        assertThat(twoDecks.placeLabel("L", "L:1")).isEqualTo("Lower deck, Seat 1");
        assertThat(twoDecks.placeLabel("U", null)).isEqualTo("Upper deck, any seat");
        assertThat(SeatingMaps.map().placeLabel("N1", "N1:A:1")).as("a venue keeps its own wording").isNull();
    }

    @Test
    void aTicket_printsTheLabelKeptAtTheSale() {
        BookingItem bus = BookingItem.builder().seatingBlockId(UUID.randomUUID()).seatingSection("U")
                .seatKey("U:3").seatLabel("Upper deck, Seat 3").build();
        assertThat(bus.placeText()).isEqualTo("Upper deck, Seat 3");
        BookingItem unit = BookingItem.builder().seatingBlockId(UUID.randomUUID()).seatingSection("VIP")
                .seatKey("VIP:T4").build();
        assertThat(unit.placeText()).as("a unit is unchanged").isEqualTo("Section VIP, T4");
    }

    @Test
    void aPlan_sellsADeckWhole_orByItsSeats_neverItsCrewSeat() {
        CheckedPlan plan = SeatingPlanValidator.check(new PlanRequest(VERSION, List.of(
                new PlanRequest.Block(FRONT, PlanBlockKind.SEATS, "l", null, List.of("l:1", "L:2", "l:9a"), null, null))),
                map(), Set.of(ADULT, FRONT));
        assertThat(plan.blocks().get(0).sectionCode()).isEqualTo("L");
        assertThat(plan.blocks().get(0).places()).containsExactly("L:1", "L:2", "L:9A");
        assertThat(plan.blocks().get(0).sellMode()).isEqualTo(SellMode.BY_SEAT);

        CheckedPlan free = SeatingPlanValidator.check(new PlanRequest(VERSION, List.of(
                new PlanRequest.Block(null, ADULT, PlanBlockKind.SECTION, "L", null, null, null, null,
                        SellMode.BY_COUNT))), map(), Set.of(ADULT));
        assertThat(free.blocks().get(0).countBlock()).as("free seating").isTrue();
        assertThat(free.blocks().get(0).placeCount()).isEqualTo(11);
    }

    @Test
    void aSeatOnTwoBlocks_isRefused_likeAVenueSeat() {
        Map<String, String> problems = problems(
                new PlanRequest.Block(FRONT, PlanBlockKind.SEATS, "L", null, List.of("L:1"), null, null),
                new PlanRequest.Block(ADULT, PlanBlockKind.SECTION, "L", null, null, null, null));
        assertThat(problems).containsKey("blocks[1]");
    }

    @Test
    void wrongDeckBlocks_areRefused_eachKeyedByItsPlace() {
        Map<String, String> problems = problems(
                new PlanRequest.Block(FRONT, PlanBlockKind.ROWS, "L", List.of("2"), null, null, null),
                new PlanRequest.Block(FRONT, PlanBlockKind.SEATS, "L", null,
                        List.of("L:8", "L:99", "L:2:1", "U:1", "L:1", "l:1"), null, null),
                new PlanRequest.Block(ADULT, PlanBlockKind.SECTION, "L", null, null, null, 5));
        assertThat(problems)
                .containsEntry("blocks[0].kind", "Deck L is sold whole or by seat: use a SECTION or SEATS block.")
                .containsEntry("blocks[1].seats[0]", "Seat L:8 is for crew and is never sold.")
                .containsEntry("blocks[1].seats[1]", "Deck L has no seat \"99\".")
                .containsEntry("blocks[1].seats[2]", "Write a seat as deck:number, like L:12.")
                .containsEntry("blocks[1].seats[3]", "Seat U:1 isn't on deck L.")
                .containsEntry("blocks[1].seats[5]", "Seat L:1 is listed twice.")
                .containsEntry("blocks[2].capacity",
                        "Only a block on a standing section takes a capacity; this block sells its seats.");
    }

    @Test
    void covers_matchesTheDeckBlock_thatSellsTheSeat() {
        CheckedPlan.Block seats = SeatingPlanValidator.check(new PlanRequest(VERSION, List.of(
                new PlanRequest.Block(FRONT, PlanBlockKind.SEATS, "L", null, List.of("L:1"), null, null))), map(),
                Set.of(FRONT)).blocks().get(0);
        CheckedPlan.Block whole = SeatingPlanValidator.check(new PlanRequest(VERSION, List.of(
                new PlanRequest.Block(ADULT, PlanBlockKind.SECTION, "L", null, null, null, null))), map(),
                Set.of(ADULT)).blocks().get(0);
        assertThat(SeatingPlanValidator.covers(map(), seats, "L:1")).isTrue();
        assertThat(SeatingPlanValidator.covers(map(), seats, "L:2")).isFalse();
        assertThat(SeatingPlanValidator.covers(map(), whole, "L:12")).isTrue();
        assertThat(SeatingPlanValidator.covers(map(), whole, "L:8")).as("crew").isFalse();
        assertThat(SeatingPlanValidator.covers(map(), whole, "L:2:1")).isFalse();
    }

    @Test
    void runs_splitAtTheAisle_atANonSeatCell_andAtACrewSeat() {
        List<List<String>> runs = SeatingSale.rows(map(), block(PlanBlockKind.SECTION, null));
        assertThat(runs).containsExactly(
                List.of("L:1", "L:2"), List.of("L:3", "L:4"),
                List.of("L:5", "L:6"), List.of("L:7"),
                List.of("L:9A", "L:10", "L:11", "L:12"));
        assertThat(SeatingSale.rows(map(), block(PlanBlockKind.SEATS, List.of("L:2", "L:3", "L:10", "L:11"))))
                .as("only the block's seats, still split at the aisle")
                .containsExactly(List.of("L:2"), List.of("L:3"), List.of("L:10", "L:11"));
    }

    @Test
    void aTypedSeat_isReadInAnyCase_andACrewSeatIsNotForSale() {
        assertThat(SeatingSale.canonicalKey(map(), "l:9a")).isEqualTo("L:9A");
        assertThat(SeatingSale.canonicalKey(map(), "L:8")).isNull();
        assertThat(SeatingSale.canonicalKey(map(), "L:2:1")).isNull();
        assertThat(SeatingSale.canonicalKey(map(), "L:404")).isNull();
    }

    @Test
    void bestAvailable_seatsAGroupSideBySide_neverAcrossTheAisle() {
        SeatingPlanBlock deck = block(PlanBlockKind.SECTION, null);
        SeatAllocator.Stock stock = SeatAllocator.Stock.seats(deck.getId(), ADULT, "L",
                SeatingSale.rows(map(), deck), Set.of("L:1", "L:4"), SeatingSale.grid(map(), deck));

        assertThat(keys(SeatAllocator.allocate(wants(2), List.of(stock))))
                .as("2 and 3 are free but the aisle is between them; 5 and 6 sit together")
                .containsExactly("L:5", "L:6");
        assertThat(keys(SeatAllocator.allocate(wants(3), List.of(stock))))
                .as("three together only across the back row")
                .containsExactly("L:9A", "L:10", "L:11");
    }

    @Test
    void aTakenSeat_suggestsTheSeatsNearestInTheGrid() {
        SeatingPlanBlock deck = block(PlanBlockKind.SECTION, null);
        SeatAllocator.Stock stock = SeatAllocator.Stock.seats(deck.getId(), ADULT, "L",
                SeatingSale.rows(map(), deck), Set.of("L:6"), SeatingSale.grid(map(), deck));
        SeatAllocator.SeatTaken taken = catchThrowableOfType(SeatAllocator.SeatTaken.class, () ->
                SeatAllocator.allocate(List.of(new SeatAllocator.Want(0, ADULT, null, "L:6")), List.of(stock)));

        assertThat(taken.taken()).containsExactly("L:6");
        assertThat(taken.nearby())
                .as("its row, its neighbour first, then the seats in front of and behind it")
                .containsExactly("L:5", "L:7", "L:2", "L:10", "L:1");
    }

    private static List<String> keys(SeatAllocator.Placement[] placed) {
        return Arrays.stream(placed).map(SeatAllocator.Placement::placeKey).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> problems(PlanRequest.Block... blocks) {
        ApiProblemException e = catchThrowableOfType(ApiProblemException.class,
                () -> SeatingPlanValidator.check(new PlanRequest(VERSION, new ArrayList<>(List.of(blocks))), map(),
                        Set.of(ADULT, FRONT)));
        assertThat(e).as("the plan should be refused").isNotNull();
        return (Map<String, String>) e.getExtra().get("blocks");
    }
}
