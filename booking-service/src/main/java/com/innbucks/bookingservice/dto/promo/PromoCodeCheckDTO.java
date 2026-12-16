package com.innbucks.bookingservice.dto.promo;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * What a valid code gives, for the checkout to show before the booking. Not a
 * reservation: the booking checks the code again, under its lock, and can
 * still refuse it (used up meanwhile, or the buyer's own limit).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "PromoCodeCheck")
public class PromoCodeCheckDTO {
    @Schema(example = "EARLY10")
    private String code;
    @Schema(example = "10% off early tickets", nullable = true)
    private String description;
    @Schema(example = "PERCENT")
    private String discountType;
    @Schema(example = "10.00")
    private BigDecimal discountValue;
    @Schema(description = "Seat categories it discounts; empty = all of them.")
    private List<UUID> categoryIds;
    @Schema(example = "2026-09-08T23:59:59+02:00", nullable = true)
    private LocalDateTime endsAt;

    /**
     * A FIXED code's discount in ZiG per ticket type (TIC-181): discountValue
     * is USD, and a ZiG booking takes a different, whole-ZiG figure off each
     * ticket. Absent for a PERCENT code (the same percentage applies in ZiG),
     * when the event does not sell in ZiG right now, or when the rate or the
     * ticket types could not be read.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(nullable = true, description = "FIXED codes only, and only while the event sells in ZiG (TIC-181): "
            + "what a ZiG booking takes off ONE ticket of each ticket type the code applies to and that is sold "
            + "in ZiG, at the price on sale now and the standard fare (a child or concession fare can differ by a "
            + "ZiG or so, as each amount is rounded to a whole ZiG). discountValue above is USD. Absent for a "
            + "PERCENT code (the same percentage comes off the ZiG price), for an event that sells in USD only, "
            + "and when the rate or the ticket types could not be read: never an error. Display only: "
            + "POST /bookings works the discount out again.")
    private List<ZwgDiscount> zwgDiscounts;

    /** One ticket type's ZiG discount (TIC-181). */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(name = "PromoCodeZwgDiscount")
    public static class ZwgDiscount {
        @Schema(example = "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11")
        private UUID categoryId;
        @Schema(description = "ZiG (currency code ZWG) off one ticket of this type: a whole ZiG", example = "28.00")
        private BigDecimal discountValue;
    }
}
