package com.innbucks.seatservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

/** One fare in {@code PUT /seat-categories/{id}/fares}; checked by the service, which names it. */
@Data
@Schema(name = "FareRequest")
public class FareRequestDTO {

    @Schema(example = "CHILD", allowableValues = {"CHILD", "CONCESSION", "DISABILITY", "INFANT"},
            requiredMode = Schema.RequiredMode.REQUIRED,
            description = "Required. Each fare type at most once per category.")
    private String fareType;

    @Schema(example = "Child", nullable = true,
            description = "Optional, at most 40 characters. Defaults: Child, Concession, Passenger with a "
                    + "disability, Infant on a lap.")
    private String name;

    @Schema(example = "PERCENT", nullable = true, allowableValues = {"FIXED", "PERCENT"},
            description = "Required for every fare but INFANT; must be left out for INFANT, which is free.")
    private String priceMode;

    @Schema(example = "10.00", nullable = true,
            description = "Required with FIXED: above 0, below the category's price, at most 2 decimals. "
                    + "A ticket is charged the lower of it and the price tier on sale.")
    private BigDecimal amount;

    @Schema(example = "50", nullable = true,
            description = "Required with PERCENT: 1 to 99, of the ticket's price after its price tier.")
    private Integer percent;
}
