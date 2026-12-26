package com.innbucks.bookingservice.dto.report;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A sales agent's own sales (V36, {@code GET /bookings/box-office/my-sales}):
 * every sale the signed-in account made as an agent in the window, newest
 * first, what it adds up to, and the cash the organizers recorded receiving.
 * Never another agent's sales and never a buyer's full contact details.
 */
@Schema(name = "AgentSalesReport", description = "Your sales as a sales agent")
public record AgentSalesReportDTO(
        @Schema(description = "First day included; null = from your first sale", nullable = true,
                example = "2026-11-01")
        LocalDate from,
        @Schema(description = "Last day included; null = up to now", nullable = true, example = "2026-11-30")
        LocalDate to,
        @Schema(description = "The event the report is filtered to; null = every event", nullable = true)
        UUID eventId,
        @Schema(description = "The sales made or voided in the window, newest first: the newest 5,000 "
                + "(see entriesTruncated)")
        List<Entry> entries,
        @Schema(description = "Counted over every sale of the window, listed or not") Totals totals,
        @Schema(description = "Cash the organisers recorded receiving from you in the window, oldest first")
        List<AgentHandoverDTO> handovers,
        @Schema(description = "true when the window holds more sales than `entries` lists; absent otherwise. "
                + "Choose a shorter period to list the older ones.", nullable = true, example = "true")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        Boolean entriesTruncated) {

    @Schema(name = "AgentSale", description = "One sale")
    public record Entry(
            @Schema(description = "The booking id, only while an online sale awaits payment (POST /payments "
                    + "takes it); null on every other sale. Key rows by confirmationNumber.", nullable = true)
            UUID bookingId,
            @Schema(example = "INN-20261114-4F2A9C") String confirmationNumber,
            UUID eventId,
            @Schema(description = "When the sale was made") LocalDateTime createdAt,
            @Schema(example = "Rufaro Moyo") String customerName,
            @Schema(description = "The buyer's phone, last four digits only", example = "****4567")
            String customerPhone,
            @Schema(example = "2") int tickets,
            @Schema(description = "What the buyer paid or owes: tickets and add-ons", example = "300.00")
            BigDecimal amount,
            @Schema(description = "CASH, or how an online sale was paid (INNBUCKS, ECOCASH, CARD); null while "
                    + "an online sale is unpaid", nullable = true, example = "CASH")
            String paymentMethod,
            @Schema(nullable = true, example = "Cash (box office)") String paymentMethodLabel,
            @Schema(description = "CONFIRMED (sold), PENDING (an online sale awaiting payment), VOIDED (a cash "
                    + "sale the organiser voided) or CANCELLED (an online sale nobody paid for)",
                    allowableValues = {"CONFIRMED", "PENDING", "VOIDED", "CANCELLED"}, example = "CONFIRMED")
            String status,
            @Schema(description = "Your commission percentage on this sale, as it was when you sold",
                    example = "5.00")
            BigDecimal commissionPercent,
            @Schema(description = "Your commission on this sale; null unless CONFIRMED", nullable = true,
                    example = "15.00")
            BigDecimal commission,
            @Schema(description = "The currency of this sale's amount and commission: USD or ZWG (TIC-180). "
                    + "The totals count each currency apart.", example = "USD")
            String currency) {
    }

    @Schema(name = "AgentSalesTotals")
    public record Totals(
            @Schema(description = "Tickets in CONFIRMED sales made in the window", example = "6") int ticketsSold,
            @Schema(description = "Cash taken: CASH sales made in the window", example = "900.00")
            BigDecimal cashTaken,
            @Schema(description = "Cash handed back: CASH sales voided in the window", example = "150.00")
            BigDecimal cashVoided,
            @Schema(description = "ONLINE sales paid, made in the window (the money went online, not to you)",
                    example = "300.00")
            BigDecimal onlineSales,
            @Schema(description = "Commission on CONFIRMED sales made in the window", example = "52.50")
            BigDecimal commissionEarned,
            @Schema(description = "Cash the organisers recorded receiving from you in the window",
                    example = "500.00")
            BigDecimal handedOver,
            @Schema(description = "cashTaken - cashVoided - handedOver: cash still to hand over. Negative = "
                    + "more was handed over than taken in this window", example = "250.00")
            BigDecimal cashOwed,
            @Schema(description = "The currency of every figure above: the cell's (USD). ZWG sales and "
                    + "handovers are only in `currencies`.", example = "USD") String currency,
            @Schema(description = "The same totals once per currency with activity, the cell's (USD) first "
                    + "(TIC-180). Cash owed is owed in its own currency.")
            List<CurrencyTotals> currencies) {
    }

    @Schema(name = "AgentSalesCurrencyTotals", description = "Your totals in one currency")
    public record CurrencyTotals(
            @Schema(example = "ZWG") String currency,
            @Schema(example = "2") int ticketsSold,
            @Schema(example = "6080.00") BigDecimal cashTaken,
            @Schema(example = "0.00") BigDecimal cashVoided,
            @Schema(example = "0.00") BigDecimal onlineSales,
            @Schema(example = "304.00") BigDecimal commissionEarned,
            @Schema(example = "3000.00") BigDecimal handedOver,
            @Schema(example = "3080.00") BigDecimal cashOwed) {
    }
}
