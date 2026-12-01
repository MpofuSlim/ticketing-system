package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** The plan rules of TIC-6, against {@link SeatingMaps#map()}. */
class SeatingPlanValidatorTest {

    private static final UUID VIP = UUID.randomUUID();
    private static final UUID GENERAL = UUID.randomUUID();
    private static final UUID FLOOR = UUID.randomUUID();
    private static final Set<UUID> EVENT_CATEGORIES = Set.of(VIP, GENERAL, FLOOR);

    private static PlanRequest.Block section(UUID category, String section, Integer capacity) {
        return new PlanRequest.Block(category, PlanBlockKind.SECTION, section, null, null, null, capacity);
    }

    private static PlanRequest.Block rows(UUID category, String section, String... rows) {
        return new PlanRequest.Block(category, PlanBlockKind.ROWS, section, List.of(rows), null, null, null);
    }

    private static PlanRequest.Block seats(UUID category, String section, String... seats) {
        return new PlanRequest.Block(category, PlanBlockKind.SEATS, section, null, List.of(seats), null, null);
    }

    private static PlanRequest.Block units(UUID category, String section, String... units) {
        return new PlanRequest.Block(category, PlanBlockKind.UNITS, section, null, null, List.of(units), null);
    }

    private static CheckedPlan check(PlanRequest.Block... blocks) {
        return SeatingPlanValidator.check(new PlanRequest(SeatingMaps.VERSION, List.of(blocks)), SeatingMaps.map(),
                EVENT_CATEGORIES);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> problems(PlanRequest request) {
        ApiProblemException e = catchThrowableOfType(ApiProblemException.class,
                () -> SeatingPlanValidator.check(request, SeatingMaps.map(), EVENT_CATEGORIES));
        assertThat(e).as("the plan should be refused").isNotNull();
        assertThat(e.getErrorCode()).isEqualTo(SeatingPlanValidator.INVALID);
        assertThat(e.getStatus().value()).isEqualTo(400);
        return (Map<String, String>) e.getExtra().get("blocks");
    }

    private static Map<String, String> problems(PlanRequest.Block... blocks) {
        return problems(new PlanRequest(SeatingMaps.VERSION, new ArrayList<>(List.of(blocks))));
    }

    @Test
    void aGoodPlan_isSpelledAsTheMap_andCountsItsPlaces() {
        CheckedPlan plan = check(
                section(FLOOR, "f", 300),
                section(GENERAL, "F", 200),
                rows(VIP, "n1", "a"),
                seats(GENERAL, "N1", "n1:b:1", "N1:B:9"),
                units(VIP, "vip", "t1"),
                units(GENERAL, "VIP", "T2"));

        assertThat(plan.blocks()).extracting(CheckedPlan.Block::sectionCode)
                .containsExactly("F", "F", "N1", "N1", "VIP", "VIP");
        assertThat(plan.blocks().get(0).countBlock()).isTrue();
        assertThat(plan.blocks().get(0).placeCount()).isEqualTo(300);
        assertThat(plan.blocks().get(2).places()).containsExactly("A");
        assertThat(plan.blocks().get(2).placeCount()).as("row A without its crew seat").isEqualTo(9);
        assertThat(plan.blocks().get(3).places()).containsExactly("N1:B:1", "N1:B:9");
        assertThat(plan.blocks().get(4).places()).containsExactly("T1");
        assertThat(plan.placesByCategory()).containsEntry(FLOOR, 300).containsEntry(VIP, 10)
                .containsEntry(GENERAL, 200 + 2 + 1);
    }

    @Test
    void aWholeSection_leavesCrewOut_andAStandingBlockWithNoCapacitySellsTheSection() {
        CheckedPlan plan = check(section(FLOOR, "F", null), section(VIP, "N1", null), section(GENERAL, "VIP", null));

        assertThat(plan.blocks().get(0).capacity()).isEqualTo(500);
        assertThat(plan.blocks().get(1).placeCount()).isEqualTo(13);
        assertThat(plan.blocks().get(1).places()).isNull();
        assertThat(plan.blocks().get(2).placeCount()).as("T3 is for crew").isEqualTo(2);
    }

    @Test
    void standingBlocks_mustFitTheSectionsCapacity_andBeSoldByCount() {
        assertThat(problems(section(FLOOR, "F", 300), section(GENERAL, "F", 201)))
                .containsEntry("blocks[1].capacity",
                        "The blocks on section F add up to 501 places, more than its 500.");
        assertThat(problems(section(FLOOR, "F", null), section(GENERAL, "F", null)))
                .containsKey("blocks[1].capacity");
        assertThat(problems(section(FLOOR, "F", 501))).containsEntry("blocks[0].capacity",
                "Section F holds 500 places, so a block on it can't sell 501.");
        assertThat(problems(section(FLOOR, "F", 0))).containsEntry("blocks[0].capacity",
                "A block must sell at least 1 place.");
        assertThat(problems(rows(FLOOR, "F", "A"))).containsEntry("blocks[0].kind",
                "Section F is standing, so it is sold by count: use a SECTION block.");
    }

    @Test
    void aSeatOrUnitIsInOneBlockOnly() {
        assertThat(problems(rows(VIP, "N1", "A"), seats(GENERAL, "N1", "N1:A:3")))
                .containsEntry("blocks[1].seats[0]",
                        "Seat N1:A:3 is already in blocks[0]. A place can be in one block only.");
        assertThat(problems(seats(GENERAL, "N1", "N1:B:3"), section(VIP, "N1", null)))
                .containsEntry("blocks[1]",
                        "Seat N1:B:3 is already in blocks[0]. A place can be in one block only.");
        assertThat(problems(units(VIP, "VIP", "T1"), units(GENERAL, "VIP", "t1")))
                .containsEntry("blocks[1].units[0]",
                        "Unit VIP:T1 is already in blocks[0]. A place can be in one block only.");
    }

    @Test
    void crewPlaces_areNeverSold() {
        assertThat(problems(seats(VIP, "N1", "N1:A:5"))).containsEntry("blocks[0].seats[0]",
                "Seat N1:A:5 is for crew and is never sold.");
        assertThat(problems(units(VIP, "VIP", "T3"))).containsEntry("blocks[0].units[0]",
                "Unit VIP:T3 is for crew and is never sold.");
    }

    @Test
    void everyPlaceNamed_mustBeOnTheMap() {
        Map<String, String> problems = problems(
                rows(VIP, "N1", "A", "Z", "a"),
                seats(GENERAL, "N1", "N1:B:2", "N1:B:7", "N2:A:1", "N1-A-1", "N1:A:x", "N1:Q:1", "N1:B:1", "n1:b:1"),
                units(VIP, "VIP", "T9"),
                section(FLOOR, "SOUTH", null));

        assertThat(problems)
                .containsEntry("blocks[0].rows[1]", "Section N1 has no row \"Z\".")
                .containsEntry("blocks[0].rows[2]", "Row A is listed twice.")
                .containsEntry("blocks[1].seats[0]", "Section N1 row B has no seat 2.")
                .containsEntry("blocks[1].seats[1]", "Section N1 row B has no seat 7.")
                .containsEntry("blocks[1].seats[2]", "Seat N2:A:1 isn't in section N1.")
                .containsEntry("blocks[1].seats[3]", "Write a seat as section:row:number, like N1:A:12.")
                .containsEntry("blocks[1].seats[4]", "\"x\" isn't a seat number.")
                .containsEntry("blocks[1].seats[5]", "Section N1 has no row \"Q\".")
                .containsEntry("blocks[1].seats[7]", "Seat N1:B:1 is listed twice.")
                .containsEntry("blocks[2].units[0]", "Section VIP has no unit \"T9\".")
                .containsEntry("blocks[3].sectionCode", "The map has no section \"SOUTH\".");
    }

    @Test
    void aBlockFitsItsSectionsType() {
        assertThat(problems(units(VIP, "N1", "A"))).containsEntry("blocks[0].kind",
                "Section N1 is seated, so it is sold by seat: use a SECTION, ROWS or SEATS block.");
        assertThat(problems(rows(VIP, "VIP", "A"))).containsEntry("blocks[0].kind",
                "Section VIP is sold by unit (each sold whole): use a SECTION or UNITS block.");
        assertThat(problems(section(VIP, "N1", 5))).containsEntry("blocks[0].capacity",
                "Only a block on a standing section takes a capacity; this block sells its seats.");
        assertThat(problems(new PlanRequest.Block(VIP, PlanBlockKind.SECTION, "N1", List.of("A"), null, null, null)))
                .containsEntry("blocks[0].rows", "Only a ROWS block lists rows.");
        assertThat(problems(new PlanRequest.Block(VIP, PlanBlockKind.ROWS, "N1", List.of(), null, null, null)))
                .containsEntry("blocks[0].rows", "List at least one row.");
    }

    @Test
    void aTicketTypeMustBeTheEvents_andEveryProblemComesBackAtOnce() {
        Map<String, String> problems = problems(new PlanRequest(UUID.randomUUID(), List.of(
                new PlanRequest.Block(UUID.randomUUID(), PlanBlockKind.SECTION, "F", null, null, null, null),
                new PlanRequest.Block(null, null, " ", null, null, null, null))));

        assertThat(problems)
                .containsEntry("layoutVersionId", "This plan was checked against another layout version.")
                .containsEntry("blocks[0].categoryId", "This ticket type isn't one of this event's.")
                .containsEntry("blocks[1].categoryId", "Choose the ticket type this block sells.")
                .containsEntry("blocks[1].kind", "Choose what the block covers: SECTION, ROWS, SEATS or UNITS.")
                .containsEntry("blocks[1].sectionCode", "Choose a section.");
        assertThat(problems(new PlanRequest(SeatingMaps.VERSION, List.of())))
                .containsEntry("blocks", "Add at least one block.");
    }

    @Test
    void aSeatedBlock_maySellByCount_butStandingAndUnitsSellOnlyTheirOwnWay() {
        CheckedPlan plan = SeatingPlanValidator.check(new PlanRequest(SeatingMaps.VERSION, List.of(
                new PlanRequest.Block(null, VIP, PlanBlockKind.ROWS, "N1", List.of("A"), null, null, null,
                        SellMode.BY_COUNT),
                new PlanRequest.Block(null, GENERAL, PlanBlockKind.SEATS, "N1", null, List.of("N1:B:1"), null,
                        null, null),
                section(FLOOR, "F", 100))), SeatingMaps.map(), EVENT_CATEGORIES);

        assertThat(plan.blocks()).extracting(CheckedPlan.Block::sellMode)
                .containsExactly(SellMode.BY_COUNT, SellMode.BY_SEAT, SellMode.BY_COUNT);
        assertThat(plan.blocks().get(0).capacity()).as("unreserved seating sells its seats").isEqualTo(9);
        assertThat(plan.blocks().get(0).countBlock()).isTrue();

        assertThat(problems(new PlanRequest.Block(null, FLOOR, PlanBlockKind.SECTION, "F", null, null, null, null,
                SellMode.BY_SEAT))).containsEntry("blocks[0].sellMode",
                "Section F is standing and has no seats, so it is sold BY_COUNT.");
        assertThat(problems(new PlanRequest.Block(null, VIP, PlanBlockKind.SECTION, "VIP", null, null, null, null,
                SellMode.BY_COUNT))).containsEntry("blocks[0].sellMode",
                "Section VIP is sold by unit, each unit whole, so it is sold BY_SEAT.");
    }

    @Test
    void theSameBlockTwice_andAPlanBiggerThanTheEvent_areRefused() {
        UUID kept = UUID.randomUUID();
        assertThat(problems(
                new PlanRequest.Block(kept, FLOOR, PlanBlockKind.SECTION, "F", null, null, null, 100, null),
                new PlanRequest.Block(kept, GENERAL, PlanBlockKind.SECTION, "F", null, null, null, 100, null)))
                .containsEntry("blocks[1].id", "This block is already in the plan as blocks[0].");

        ApiProblemException tooBig = catchThrowableOfType(ApiProblemException.class, () -> SeatingPlanValidator.check(
                new PlanRequest(SeatingMaps.VERSION, List.of(section(FLOOR, "F", 450), units(VIP, "VIP", "T1"))),
                SeatingMaps.map(), EVENT_CATEGORIES, 450));
        assertThat(tooBig.getExtra().get("blocks")).isEqualTo(Map.of("capacity", "The plan sells 451 places, "
                + "more than the event's capacity of 450. Raise the event's capacity or sell fewer places."));
        assertThat(SeatingPlanValidator.check(new PlanRequest(SeatingMaps.VERSION, List.of(section(FLOOR, "F", 449),
                units(VIP, "VIP", "T1"))), SeatingMaps.map(), EVENT_CATEGORIES, 450).totalPlaces()).isEqualTo(450);
    }

    @Test
    void covers_tellsWhetherAChangedBlockStillHoldsATakenPlace() {
        CheckedPlan plan = check(rows(VIP, "N1", "A"), seats(GENERAL, "N1", "N1:B:1"), units(FLOOR, "VIP", "T1"),
                section(FLOOR, "F", 10));
        CheckedPlan.Block rowsBlock = plan.blocks().get(0);
        CheckedPlan.Block seatsBlock = plan.blocks().get(1);
        CheckedPlan.Block unitsBlock = plan.blocks().get(2);

        assertThat(SeatingPlanValidator.covers(SeatingMaps.map(), rowsBlock, "N1:A:3")).isTrue();
        assertThat(SeatingPlanValidator.covers(SeatingMaps.map(), rowsBlock, "N1:B:3")).isFalse();
        assertThat(SeatingPlanValidator.covers(SeatingMaps.map(), rowsBlock, "N1:A:5")).as("crew").isFalse();
        assertThat(SeatingPlanValidator.covers(SeatingMaps.map(), seatsBlock, "N1:B:1")).isTrue();
        assertThat(SeatingPlanValidator.covers(SeatingMaps.map(), seatsBlock, "N1:B:3")).isFalse();
        assertThat(SeatingPlanValidator.covers(SeatingMaps.map(), unitsBlock, "VIP:T1")).isTrue();
        assertThat(SeatingPlanValidator.covers(SeatingMaps.map(), unitsBlock, "VIP:T2")).isFalse();
        assertThat(SeatingPlanValidator.covers(SeatingMaps.map(), plan.blocks().get(3), "F")).isFalse();
    }

    @Test
    void problemsAreCapped() {
        List<String> seatsList = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            seatsList.add("N1:Z:" + i);
        }
        Map<String, String> problems = problems(new PlanRequest.Block(VIP, PlanBlockKind.SEATS, "N1", null,
                seatsList, null, null));

        assertThat(problems).hasSize(SeatingPlanValidator.MAX_ERRORS + 1)
                .containsEntry("more", "And 50 more problems. Fix these and check again.");
    }
}
