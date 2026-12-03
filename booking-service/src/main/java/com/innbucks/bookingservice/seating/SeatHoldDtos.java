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
            @Schema(description = "How many seats and units are kept off sale.", example = "2") int count,
            List<HeldSeatView> seats,
            @Schema(description = "Blocks sold by count (standing, unreserved) with places kept off sale.")
            List<BlockHoldView> blocks) { }

    @Schema(name = "BlockHoldRequest")
    public record BlockHoldBody(
            @Schema(description = "Required. How many of the block's places to keep off sale, 0 or more: the "
                    + "new total, not an addition. 0 puts them all back on sale.", example = "20") Integer places,
            @Schema(description = "Conditional: required when places is above 0, 1 to 200 characters.",
                    example = "Sponsor allocation") String reason) { }

    @Schema(name = "BlockHold")
    public record BlockHoldView(
            UUID blockId,
            @Schema(example = "F") String sectionCode,
            UUID categoryId,
            @Schema(description = "The block's places.", example = "400") int capacity,
            @Schema(example = "120") int sold,
            @Schema(description = "Held for buyers paying now.", example = "4") int held,
            @Schema(description = "Kept off sale.", example = "20") int keptOffSale,
            @Schema(description = "What buyers can still get: capacity - sold - held - keptOffSale.",
                    example = "256") int free,
            @Schema(example = "Sponsor allocation") String reason,
            @Schema(description = "As for seats: \"You\", \"InnBucks\", or the account for staff.",
                    example = "You") String heldBy,
            LocalDateTime heldAt) {

        static BlockHoldView of(SeatHoldService.BlockHold h, SeatingPlanEndpoints.Caller caller) {
            return new BlockHoldView(h.blockId(), h.sectionCode(), h.categoryId(), h.capacity(), h.sold(), h.held(),
                    h.keptOffSale(), h.free(), h.reason(), h.heldBy() == null ? null : who(h.heldBy(), caller),
                    h.heldAt());
        }
    }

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
            @Schema(description = "HOLD or RELEASE for a seat; SET for a count block, whose seatKey is its "
                    + "section code.", example = "HOLD") String action,
            @Schema(description = "SET only: how many of the block's places are now kept off sale.")
            Integer places,
            @Schema(example = "Camera position") String reason,
            @Schema(description = "Who did it, as for heldBy.", example = "You") String by,
            LocalDateTime at) {

        static HistoryEntry of(SeatHoldEvent e, SeatingPlanEndpoints.Caller caller) {
            return new HistoryEntry(e.getPlaceKey(), e.getAction().name(), e.getPlaces(), e.getReason(),
                    who(e.getActor(), caller), e.getAt());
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
