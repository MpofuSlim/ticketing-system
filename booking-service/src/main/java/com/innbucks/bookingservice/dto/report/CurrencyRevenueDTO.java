package com.innbucks.bookingservice.dto.report;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;

/**
 * A revenue summary's figures for ONE currency (TIC-180): the same meaning as
 * the top-level fields of {@link RevenueSummaryDTO}, counted only over the
 * bookings paid in {@code currency}. Amounts in different currencies are never
 * added together.
 */
@Schema(name = "OrganizerCurrencyRevenue",
        description = "The revenue summary's figures for the bookings paid in one currency.")
public record CurrencyRevenueDTO(
        @Schema(example = "ZWG", description = "USD (the cell's) or ZWG.") String currency,
        @Schema(example = "12") long confirmedBookings,
        @Schema(example = "30") long ticketsSold,
        @Schema(example = "91200.00") BigDecimal grossRevenue,
        @Schema(example = "91200.00") BigDecimal cashCollected,
        @Schema(example = "0.00") BigDecimal pointsRedeemed,
        @Schema(example = "1") long refundedBookings,
        @Schema(example = "3040.00") BigDecimal refundedAmount,
        @Schema(example = "88160.00") BigDecimal netRevenue,
        @Schema(example = "7346.67") BigDecimal averageOrderValue,
        @Schema(description = "netRevenue split by how these bookings were paid, largest amount first.")
        List<PaymentMethodRevenueDTO> byPaymentMethod
) {
}
