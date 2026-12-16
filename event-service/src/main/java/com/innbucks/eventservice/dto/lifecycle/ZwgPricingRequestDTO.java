package com.innbucks.eventservice.dto.lifecycle;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** PUT /events/{id}/zwg-pricing (TIC-180). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "ZwgPricingRequest")
public class ZwgPricingRequestDTO {

    @Schema(example = "OWN_PRICES", nullable = true, allowableValues = {"NONE", "OFFICIAL_RATE", "OWN_PRICES"},
            description = "Optional. NONE (or null, or left out): USD only. OFFICIAL_RATE: buyers may also pay in "
                    + "ZWG, at the USD prices converted at InnBucks' official rate. OWN_PRICES: buyers may also pay in "
                    + "ZWG, at the ZWG price set on each ticket type (PUT /seat-categories/{id}/zwg-price).")
    private String zwgPricing;
}
