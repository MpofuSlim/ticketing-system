package com.innbucks.seatservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.UUID;

/** A fare type as every category answer shows it (V13, TIC-75). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "Fare",
        description = "A fare a buyer can pick for one ticket of the category, sold on the category's own stock. "
                + "A ticket with no fare is the category's price.")
public class FareDTO {

    @Schema(example = "c3d4e5f6-0a1b-4c2d-8e3f-4a5b6c7d8e01")
    private UUID id;

    @Schema(example = "CHILD", allowableValues = {"CHILD", "CONCESSION", "DISABILITY", "INFANT"},
            description = "What the buyer sends as seats[i].fareType.")
    private String fareType;

    @Schema(example = "Child", description = "What the buyer and the ticket read.")
    private String name;

    @Schema(example = "PERCENT", nullable = true, allowableValues = {"FIXED", "PERCENT"},
            description = "Null for INFANT, which is free.")
    private String priceMode;

    @Schema(example = "10.00", nullable = true, description = "FIXED only: the fare's price.")
    private BigDecimal amount;

    @Schema(example = "50", nullable = true, description = "PERCENT only: 1 to 99, of the ticket's price after "
            + "its price tier.")
    private Integer percent;

    @Schema(example = "37.50", nullable = true,
            description = "What a ticket at this fare costs now: the price tier on sale now, then the fare. "
                    + "0.00 for INFANT. Display only: the booking prices it again when it is made.")
    private BigDecimal currentPrice;

    @Schema(example = "false", description = "True for INFANT: free, takes no seat or place, and needs a ticket "
            + "that is not an infant's in the same booking (at most one infant per such ticket).")
    private boolean noPlace;
}
