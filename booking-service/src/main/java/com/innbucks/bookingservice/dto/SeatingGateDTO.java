package com.innbucks.bookingservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A gate that serves a seated ticket's section (TIC-43), as the approved map
 * named it when the ticket was sold. Also the element stored in
 * {@code booking_items.seating_gates}: a later map version never changes what
 * a sold ticket says.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "SeatingGate")
public class SeatingGateDTO {

    @Schema(description = "The gate's code on the map; what a scanner at that gate sends.", example = "G3")
    private String code;

    @Schema(description = "The gate's name as the map gives it; absent when the map names none.", example = "Gate 3")
    private String name;

    /** What a ticket prints: the name, else "gate" and the code. */
    public String label() {
        return name == null || name.isBlank() ? "gate " + code : name.trim();
    }
}
