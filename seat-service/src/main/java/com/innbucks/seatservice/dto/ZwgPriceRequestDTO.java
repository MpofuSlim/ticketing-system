package com.innbucks.seatservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/** Body of {@code PUT /seat-categories/{id}/zwg-price} (TIC-180). */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "ZwgPriceRequest", description = "A ticket type's own ZWG price; null removes it.")
public class ZwgPriceRequestDTO {

    @Schema(nullable = true, example = "3000.00",
            description = "The own ZWG price: above 0, at most 2 decimals. null (or left out) removes it.")
    private BigDecimal zwgPrice;
}
