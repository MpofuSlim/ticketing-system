package com.innbucks.bookingservice.seating;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Keeping single seats off sale (TIC-7): request and response shapes. */
public final class SeatHoldDtos {

    private SeatHoldDtos() {
    }

    @Schema(name = "SeatHoldRequest")
    public record HoldBody(
            @Schema(description = "Required. 1 to 500 seat or unit keys, any letter case: `N1:A:12`, `VIP:T4`, a "
                    + "bus seat `L:12`. Each must be sold by seat on the plan.",
                    example = "[\"N1:A:12\",\"N1:A:13\"]") List<String> seatKeys,
            @Schema(description = "Required. Why, 1 to 200 characters (HTML stripped). Shown to the organizer and "
                    + "staff, never to buyers.", example = "Camera position") String reason) { }

    @Schema(name = "SeatReleaseRequest")
    public record ReleaseBody(
            @Schema(description = "Required. 1 to 500 seat or unit keys, any letter case.",
                    example = "[\"N1:A:12\"]") List<String> seatKeys,
            @Schema(description = "Optional. Why they go back on sale, up to 200 characters; kept in the record.",
                    example = "Camera moved") String reason) { }

    @Schema(name = "HeldSeat")
    public record HeldSeatView(
            @Schema(example = "N1:A:12") String seatKey,
            @Schema(example = "N1") String sectionCode,
            UUID blockId,
            @Schema(description = "The ticket type the seat would sell as.") UUID categoryId,
            @Schema(example = "Camera position") String reason,
            @Schema(description = "Who kept it off sale: staff see the account; an organizer sees \"You\" for "
                    + "their own holds and \"InnBucks\" for staff's.", example = "You") String heldBy,
            LocalDateTime heldAt) {

        static HeldSeatView of(SeatHoldService.HeldSeat s, SeatingPlanEndpoints.Caller caller) {
            return new HeldSeatView(s.seatKey(), s.sectionCode(), s.blockId(), s.categoryId(), s.reason(),
                    who(s.heldBy(), caller), s.heldAt());
        }
    }

    @Schema(name = "SeatHolds")
    public record HoldsView(
            @Schema(description = "How many seats are kept off sale.", example = "2") int count,
            List<HeldSeatView> seats) { }

    @Schema(name = "SeatHoldResult")
    public record HoldView(
            @Schema(description = "The seats this call kept off sale.") List<HeldSeatView> held,
            @Schema(description = "Seats that already were kept off sale: left as they were (their reason "
                    + "unchanged).") List<String> alreadyHeld) { }

    @Schema(name = "SeatReleaseResult")
    public record ReleaseView(
            @Schema(description = "The seats back on sale, as the map spells them.") List<String> released,
            @Schema(description = "Seats that weren't kept off sale (free, held for a buyer or sold): left as "
                    + "they are.") List<String> notHeld) { }

    @Schema(name = "SeatHoldEvent")
    public record HistoryEntry(
            @Schema(example = "N1:A:12") String seatKey,
            @Schema(description = "HOLD or RELEASE.", example = "HOLD") String action,
            @Schema(example = "Camera position") String reason,
            @Schema(description = "Who did it, as for heldBy.", example = "You") String by,
            LocalDateTime at) {

        static HistoryEntry of(SeatHoldEvent e, SeatingPlanEndpoints.Caller caller) {
            return new HistoryEntry(e.getPlaceKey(), e.getAction().name(), e.getReason(), who(e.getActor(), caller),
                    e.getAt());
        }
    }

    /** Staff see who; an organizer never learns which staff account acted on their event. */
    static String who(String actor, SeatingPlanEndpoints.Caller caller) {
        if (caller.staff()) {
            return actor;
        }
        return caller.organizerUuid() != null && caller.organizerUuid().toString().equals(actor) ? "You" : "InnBucks";
    }
}
