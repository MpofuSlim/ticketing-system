package com.innbucks.bookingservice.dto.invoice;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;

/**
 * Platform-wide invoice dashboard totals. {@code outstanding*} covers unpaid
 * money still owed (ISSUED + OVERDUE).
 */
@Schema(name = "InvoiceSummary", description = "Aggregate invoice counts and amounts across all organizers.")
public record InvoiceSummaryResponse(
        @Schema(example = "210") long totalInvoices,
        @Schema(description = "Sum of every invoice total ever issued.", example = "82540.00") BigDecimal totalBilled,
        @Schema(example = "12") long issuedCount,
        @Schema(example = "3") long overdueCount,
        @Schema(example = "190") long paidCount,
        @Schema(example = "5") long cancelledCount,
        @Schema(description = "Unpaid money owed = ISSUED + OVERDUE totals.", example = "9320.00")
        BigDecimal outstandingAmount,
        @Schema(description = "Money settled (PAID totals).", example = "72100.00") BigDecimal paidAmount,
        @Schema(description = "The currency of every figure above: the cell's (USD). Invoices billed in ZWG are "
                + "only in `currencies`.", example = "USD") String currency,
        @Schema(description = "The same figures once per currency invoiced, the cell's (USD) first (TIC-180). "
                + "Amounts in different currencies are never added together.")
        List<CurrencySummary> currencies
) {
    /** A summary with no per-currency list (kept for callers built before it existed). */
    public InvoiceSummaryResponse(long totalInvoices, BigDecimal totalBilled, long issuedCount, long overdueCount,
                                  long paidCount, long cancelledCount, BigDecimal outstandingAmount,
                                  BigDecimal paidAmount, String currency) {
        this(totalInvoices, totalBilled, issuedCount, overdueCount, paidCount, cancelledCount, outstandingAmount,
                paidAmount, currency, List.of());
    }

    @Schema(name = "InvoiceCurrencySummary", description = "The dashboard figures for the invoices in one currency.")
    public record CurrencySummary(
            @Schema(example = "ZWG") String currency,
            @Schema(example = "4") long totalInvoices,
            @Schema(example = "18240.00") BigDecimal totalBilled,
            @Schema(example = "1") long issuedCount,
            @Schema(example = "0") long overdueCount,
            @Schema(example = "3") long paidCount,
            @Schema(example = "0") long cancelledCount,
            @Schema(example = "4560.00") BigDecimal outstandingAmount,
            @Schema(example = "13680.00") BigDecimal paidAmount) {
    }
}
