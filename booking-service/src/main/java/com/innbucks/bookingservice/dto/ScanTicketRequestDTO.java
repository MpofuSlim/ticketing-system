package com.innbucks.bookingservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
@Schema(name = "ScanTicketRequest",
        description = "Body for an EVENT_ORGANIZER, or a gate scanner on the InnBucks super app, to " +
                      "redeem a ticket at the gate. The ticketNumber is the value embedded in the QR — " +
                      "the scanner reads it off the customer's phone and POSTs it here. The scanner's " +
                      "identity comes from the JWT; the body carries the ticket and the event being " +
                      "scanned for.")
public class ScanTicketRequestDTO {

    @NotBlank(message = "ticketNumber is required")
    @Schema(example = "20260619-7KQ4M-9XZ2B",
            description = "Per-seat ticket identifier, encoded in the QR. Unique across all bookings. "
                    + "Issued as yyyyMMdd-XXXXX-XXXXX (upper-case Crockford base32); tickets issued "
                    + "before that are yyyyMMdd-DDDDDL (e.g. 20260619-48291X) and stay valid. A scanned "
                    + "value is sent as read. A TYPED value may drop the dashes, add spaces or use lower "
                    + "case (202606197kq4m9xz2b): it is read as the issued number, with no letter swapped "
                    + "for another.")
    private String ticketNumber;

    @Schema(example = "5772554b-9c1d-4e2f-a3b4-c5d6e7f8a9b0", nullable = true,
            description = "The event the scanner is scanning for. REQUIRED from a super-app scanner (a "
                    + "CUSTOMER session); optional for the organizer. When sent, a ticket for any other "
                    + "event is WRONG_EVENT and is not redeemed.")
    private java.util.UUID eventId;

    @jakarta.validation.constraints.Size(max = 40, message = "gateCode is at most 40 characters")
    @Schema(example = "G1", nullable = true,
            description = "Optional (TIC-44): the code of the gate this scanner stands at, as the venue's "
                    + "seating map names it. Sent, a seated ticket whose section that gate doesn't serve is "
                    + "WRONG_GATE, with the right gates, and is not redeemed. Ignored for a ticket with no "
                    + "seating plan, a section the map gives no gate, and a ticket already scanned.")
    private String gateCode;
}
