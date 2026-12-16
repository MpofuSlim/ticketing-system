package com.innbucks.eventservice.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * What the cheapest ticket to an event costs if booked now, for event cards:
 * "Early bird from $100". Worked out on every request from the event's seat
 * categories (a price tier closes on time on every replica), from the
 * categories that still have seats; the categories' layout and counts may be
 * up to 30 seconds old.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "EventPriceFrom",
        description = "The lowest price a ticket to this event costs if booked now, for cards and filters. "
                + "Null when the event has no seat categories, or seat-service could not be asked.")
public class EventPriceFromDTO {

    @Schema(example = "100.00",
            description = "What the cheapest ticket costs now: its category's current price, i.e. the price "
                    + "tier on sale, else the full price.")
    private BigDecimal currentPrice;

    @Schema(example = "150.00",
            description = "That category's full price. Equal to currentPrice when no tier applies; show it "
                    + "struck through when it is higher.")
    private BigDecimal fullPrice;

    @Schema(example = "Early bird", nullable = true,
            description = "The price tier currentPrice comes from; null at the full price.")
    private String tierName;

    @Schema(example = "VIP", description = "The category that cheapest ticket is in.")
    private String categoryName;

    @Schema(example = "false",
            description = "True when every category is sold out; the prices then describe the cheapest "
                    + "category anyway.")
    private boolean soldOut;

    /**
     * The same "from" price in ZiG (TIC-181), when the event also sells in ZiG
     * ({@code zwgPricing} set): absent for a USD-only event, and when the
     * official rate is not in force or could not be read.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(nullable = true,
            description = "The cheapest ticket in ZiG (TIC-181), present only when the event also sells in ZiG "
                    + "(zwgPricing set): at own prices from the ticket types' own ZiG prices (a type with none "
                    + "is not sold in ZiG and is skipped, so this may be another ticket type than the USD one), "
                    + "at the official rate the USD prices x InnBucks' official rate. Whole ZiG, worked out on "
                    + "each request exactly as a ZiG booking rounds. Absent when the event sells in USD only, "
                    + "no ticket type is sold in ZiG, or the official rate is not in force or could not be read.")
    private ZwgPriceFrom zwg;

    /** The cheapest ticket in ZiG (currency code ZWG), TIC-181. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(name = "EventPriceFromZwg")
    public static class ZwgPriceFrom {
        @Schema(example = "2680.00", description = "What the cheapest ticket costs now in ZiG.")
        private BigDecimal currentPrice;
        @Schema(example = "4020.00", description = "That ticket type's full price in ZiG.")
        private BigDecimal fullPrice;
        @Schema(example = "Early bird", nullable = true,
                description = "The price tier currentPrice comes from; null at the full price.")
        private String tierName;
        @Schema(example = "VIP", description = "The ticket type that cheapest ZiG ticket is in.")
        private String categoryName;
        @Schema(example = "false", description = "True when every ticket type sold in ZiG is sold out.")
        private boolean soldOut;
    }
}
