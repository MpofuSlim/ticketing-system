package com.innbucks.bookingservice.zwg;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What an event costs in each currency it sells in ({@code GET /bookings/currencies/{eventId}},
 * TIC-180). Display only: a booking prices itself in its claim, by the same
 * converter, so a quote and the booking made from it agree unless a price
 * tier closes or the official rate moves in between.
 */
@Schema(name = "CurrencyQuote", description = "An event's prices in each currency it sells in")
public record CurrencyQuoteDTO(
        UUID eventId,
        @Schema(description = "The currencies a booking may ask for, USD first", example = "[\"USD\", \"ZWG\"]")
        List<String> currencies,
        @Schema(description = "How ZWG is priced: OFFICIAL_RATE or OWN_PRICES; null when ZWG is not offered now",
                nullable = true, example = "OFFICIAL_RATE")
        String zwgPricing,
        @Schema(description = "The official rate ZWG prices are worked out at; null at own prices or when ZWG "
                + "is not offered", nullable = true)
        Rate rate,
        List<Category> categories) {

    @Schema(name = "CurrencyQuoteRate")
    public record Rate(
            @Schema(description = "ZWG for 1 USD", example = "26.830000") BigDecimal ratePerUsd,
            @Schema(description = "When this rate took effect (UTC)", example = "2026-12-01T06:00:00Z")
            Instant effectiveFrom) {
    }

    /** {@code price} is the full price; {@code currentPrice} what a booking made now pays (the open tier). */
    @Schema(name = "CurrencyQuotePrice")
    public record Price(
            @Schema(example = "10.00") BigDecimal price,
            @Schema(example = "8.00") BigDecimal currentPrice) {
    }

    @Schema(name = "CurrencyQuoteCategory")
    public record Category(
            UUID categoryId,
            @Schema(example = "VIP") String name,
            Price usd,
            @Schema(description = "Null when this ticket type is not sold in ZWG", nullable = true)
            Price zwg,
            List<AddOn> addOns,
            List<Fare> fares) {
    }

    @Schema(name = "CurrencyQuoteAddOn")
    public record AddOn(
            UUID addOnId,
            @Schema(example = "Parking pass") String name,
            @Schema(example = "5.00") BigDecimal usd,
            @Schema(nullable = true, example = "134.00") BigDecimal zwg) {
    }

    /** A fare's price from the ticket type's current price (the open tier). */
    @Schema(name = "CurrencyQuoteFare")
    public record Fare(
            @Schema(example = "CHILD") String fareType,
            @Schema(example = "Child") String name,
            @Schema(example = "4.00") BigDecimal usd,
            @Schema(nullable = true, example = "107.00") BigDecimal zwg) {
    }
}
