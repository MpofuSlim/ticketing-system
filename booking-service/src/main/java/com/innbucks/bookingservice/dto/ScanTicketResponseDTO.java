package com.innbucks.bookingservice.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Result of a ticket-scan attempt. Status drives the scanner's UI:
 * <ul>
 *   <li>{@code ALLOWED} — green tick, customer walks in.</li>
 *   <li>{@code ALREADY_REDEEMED} — red toast with {@code redeemedAt} +
 *       {@code redeemedByName} so the gate-staff can decide whether to
 *       let them through manually ("scanned by Tariro at 19:42").</li>
 *   <li>{@code TICKET_NOT_FOUND} — bogus QR / typo in the ticket number.</li>
 *   <li>{@code BOOKING_NOT_CONFIRMED} — booking exists but is PENDING or
 *       CANCELLED, so the ticket isn't actually paid for yet.</li>
 *   <li>{@code WRONG_ORGANIZER} — an organizer scanned a ticket for another
 *       organizer's event. Returned with no audit fields.</li>
 *   <li>{@code NOT_ASSIGNED_TO_EVENT} — a super-app scanner whose number is
 *       not on the named event's team (or whose invite is not accepted, or is
 *       switched off). Distinct from WRONG_ORGANIZER so the scanner can say
 *       "you're not on the roster for this event" vs "wrong organizer".</li>
 *   <li>{@code WRONG_EVENT} — a ticket for another event than the one the
 *       scanner is scanning for.</li>
 *   <li>{@code WRONG_EVENT_DAY} — today is not one of the event's days.</li>
 *   <li>{@code WRONG_GATE} — the scanner named its gate and the ticket's
 *       section is served by other gates (TIC-44).</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "ScanTicketResponse")
public class ScanTicketResponseDTO {

    @Schema(description = "Outcome of the scan.")
    private Status status;

    @Schema(example = "20260619-7KQ4M-9XZ2B", description = "The ticket that was scanned (echoed back).")
    private String ticketNumber;

    @Schema(nullable = true, description = "Internal booking item id — included for any successful or " +
                                           "already-redeemed scan so the scanner UI can deep-link.")
    private UUID bookingItemId;

    @Schema(example = "2026-06-19T19:42:11", nullable = true,
            description = "When this ticket was first redeemed. Present on ALLOWED (the scan that just " +
                          "happened) and on ALREADY_REDEEMED (the earlier scan that won the race).")
    private LocalDateTime redeemedAt;

    @Schema(example = "Tariro Chikomo", nullable = true,
            description = "Display name of whoever scanned: the organizer, or the name the organizer " +
                          "gave a super-app gate scanner. Same value " +
                          "regardless of whether the scanning user has since been disabled or " +
                          "renamed — denormalised at scan time so the audit trail is stable.")
    private String redeemedByName;

    @Schema(example = "Tendai Ncube", nullable = true,
            description = "Who this ticket was issued to — the named attendee if the purchaser gave one, "
                          + "otherwise the purchaser. Present on ALLOWED and ALREADY_REDEEMED so gate staff "
                          + "can greet the holder / check an ID; null for bookings that pre-date names.")
    private String holderName;

    @Schema(example = "VIP", nullable = true,
            description = "The ticket's seat category. Present on ALLOWED and ALREADY_REDEEMED.")
    private String categoryName;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    @Schema(example = "Child", nullable = true,
            description = "The fare the ticket was bought at (TIC-75), e.g. \"Child\" or \"Infant on a lap\", so "
                    + "the gate can check the holder. Absent at the standard fare and on every refusal.")
    private String fareName;

    // The ticket's add-ons by name (V33), e.g. "Parking pass", on ALLOWED and
    // ALREADY_REDEEMED; [] when none. Display only: not redeemed on their own.
    // Absent on every refusal.
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    @Schema(description = "The ticket's add-ons by name, on ALLOWED and ALREADY_REDEEMED; [] when none.",
            example = "[\"Parking pass\"]")
    private java.util.List<String> addOns;

    @io.swagger.v3.oas.annotations.media.Schema(description = "The ticket's assigned number (bib or seat), given when it is paid for. Absent when it has none.", example = "T014")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String assignedNumber;

    @io.swagger.v3.oas.annotations.media.Schema(description = "What the number is called, e.g. Bib, Seat, Table. Absent when the ticket has no number.", example = "Bib")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String numberLabel;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-43): where the ticket sits, in words.", example = "Section N1, Row A, Seat 12")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String seatLabel;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-43): the seat or unit, as section:row:seat or section:unit. Absent when sold by count.", example = "N1:A:12")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String seatKey;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-43): the map section.", example = "N1")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String seatSection;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-43): the gates that serve the ticket's section. Absent when the map names none.")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private java.util.List<com.innbucks.bookingservice.dto.SeatingGateDTO> seatGates;

    @io.swagger.v3.oas.annotations.media.Schema(description = "Only on an event sold on a seating plan (TIC-43): the gates in words. Absent when the map names none.", example = "North Gate or Gate 3")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String gateLabel;

    /**
     * The event's first market-local day. Populated ONLY on
     * {@link Status#WRONG_EVENT_DAY}, so gate staff can tell someone "come back
     * on the 14th" rather than an unactionable "wrong day"; omitted from every
     * other outcome by the class-level NON_NULL.
     *
     * <p>No disclosure concern: reaching this refusal means the caller already
     * passed both WRONG_ORGANIZER and NOT_ASSIGNED_TO_EVENT, so they are
     * authorised for this event and its schedule is not news to them.
     *
     * <p>A LocalDate, not an instant — the answer is a calendar day in the
     * market's own clock, and rendering it as a timestamp would invite the
     * client to re-zone it and land on the wrong day.
     */
    private java.time.LocalDate eventDate;

    public enum Status {
        ALLOWED,
        ALREADY_REDEEMED,
        TICKET_NOT_FOUND,
        BOOKING_NOT_CONFIRMED,
        WRONG_ORGANIZER,
        NOT_ASSIGNED_TO_EVENT,
        /**
         * The ticket is genuine and this scanner is authorised for it, but today
         * is not one of the event's market-local days. The ticket is NOT
         * redeemed — it stays valid for its own day.
         */
        WRONG_EVENT_DAY,
        /**
         * The ticket is for another event than the one the scanner is scanning
         * for ({@code eventId}). NOT redeemed. Sent whenever the request names
         * an event; a super-app scanner always does.
         */
        WRONG_EVENT,
        /**
         * TIC-44: the scanner named its gate ({@code gateCode}) and the ticket's
         * section is served by other gates. NOT redeemed: the answer carries
         * the seat and the right gates ({@code seatGates}, {@code gateLabel}).
         */
        WRONG_GATE
    }
}
