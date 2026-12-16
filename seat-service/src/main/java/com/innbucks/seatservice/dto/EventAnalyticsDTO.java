package com.innbucks.seatservice.dto;

import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

// Aggregated analytics for a whole event. Combines:
//   - per-category breakdowns (category metadata, seat-status counts,
//     paginated bookings + per-category revenue), and
//   - event-level rollup totals across every category in the event.
//
// `bookingServiceReachable=false` means booking-service was down at fetch
// time — the booking sub-fields then reflect what we know from seat-service
// alone (zeros / empty list) so callers can render the rest of the page.
//
// Pagination: `page` and `size` query params apply per-category; each
// category's `bookings.items` list is sliced to that page. The aggregate
// counts and revenue numbers above `items` are always computed across the
// full set, so totals don't change as the consumer pages through.
//
// Currencies (TIC-180): a booking paid in ZWG carries ZWG prices. Every
// revenue figure (pending, paid, potential, projected) is in the cell's
// currency (`currency`, USD) and counts only the bookings paid in it; the
// revenue of bookings paid in another currency is in `otherCurrencies`, never
// added to the USD figures. Record counts still count every booking.
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventAnalyticsDTO {

    private UUID eventId;
    private int categoryCount;
    private EventTotals totals;
    private List<CategoryAnalytics> categories;
    private boolean bookingServiceReachable;
    private LocalDateTime fetchedAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EventTotals {
        // Seats summed across every category's seats table.
        private long totalSeats;
        private long availableSeats;
        private long lockedSeats;
        private long bookedSeats;
        // Booking record counts across every category in the event.
        // Buckets are mutually exclusive: pending + paid + cancelled = total.
        // PENDING is a temporary seat hold, not a real booking — it is NOT
        // rolled into a "active" bucket.
        private int totalBookings;
        private int pendingBookings;    // PENDING — seat held, payment not yet received
        private int paidBookings;       // CONFIRMED — payment received, seat permanently sold
        private int cancelledBookings;  // CANCELLED — released (user-cancelled or hold expired)
        // Revenue is reported as held vs real vs theoretical max. PENDING
        // money is intentionally excluded from the "real money" number.
        private BigDecimal pendingRevenue;   // sum priceAtBooking for PENDING — money on hold, not booked yet
        private BigDecimal paidRevenue;      // sum priceAtBooking for CONFIRMED — actual money in
        private BigDecimal potentialRevenue; // sum (totalSeats × price) per category — ceiling
        // Sum of each category's projectedRevenue; null when any category's is unknown.
        private BigDecimal projectedRevenue;
        private LocalDateTime mostRecentBookingAt;
        // The currency of every revenue figure above: the cell's (USD).
        private String currency;
        // Revenue of bookings paid in another currency (ZWG), one entry per currency.
        private List<CurrencyRevenue> otherCurrencies;
    }

    // The revenue of the bookings paid in one currency other than the cell's
    // (TIC-180): never added to the cell currency's figures.
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CurrencyRevenue {
        private String currency;
        private int pendingRecords;
        private int paidRecords;
        private BigDecimal pendingRevenue;
        private BigDecimal paidRevenue;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CategoryAnalytics {
        private CategoryInfo category;
        private SeatStatusCounts seatStatusCounts;
        private BookingStats bookings;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CategoryInfo {
        private UUID id;
        private UUID eventId;
        private String name;
        private String description;
        private BigDecimal price;
        private Integer totalSeats;
        // Counter maintained on the SeatCategory row (decrement/increment via
        // SeatCategoryRepository). Compare with seatStatusCounts.available
        // (the live count from the seats table) to spot drift.
        private Integer cachedAvailableSeats;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SeatStatusCounts {
        private long total;
        private long available;
        private long locked;
        private long booked;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BookingStats {
        // Aggregates across the FULL set, not just the current page.
        // Buckets are mutually exclusive: pending + paid + cancelled = total.
        // PENDING is a temporary seat hold, not a real booking — it is NOT
        // rolled into a "active" bucket.
        private int totalRecords;
        private int pendingRecords;    // PENDING — seat held, payment not yet received
        private int paidRecords;       // CONFIRMED — payment received, seat permanently sold
        private int cancelledRecords;  // CANCELLED — released (user-cancelled or hold expired)
        // Revenue is reported as held vs real vs theoretical max. PENDING
        // money is intentionally excluded from the "real money" number.
        private BigDecimal pendingRevenue;   // sum priceAtBooking for PENDING — money on hold, not booked yet
        private BigDecimal paidRevenue;      // sum priceAtBooking for CONFIRMED — actual money in
        private BigDecimal potentialRevenue; // totalSeats × price (max if every seat sold)
        // Revenue if every remaining ticket sold now: the tickets held or sold
        // at the price they were booked at, plus the unsold ones at the price
        // each would cost now (the open price tiers in order, then the full
        // price). Null when booking-service could not be asked.
        private BigDecimal projectedRevenue;
        private LocalDateTime mostRecentBookingAt;
        // The currency of every revenue figure above: the cell's (USD).
        private String currency;
        // Revenue of this category's bookings paid in another currency (ZWG).
        private List<CurrencyRevenue> otherCurrencies;
        // Pagination metadata for the items slice below.
        private int pageNumber;
        private int pageSize;
        private int totalPages;
        // Page-sized slice of bookings, most recent first. Includes CANCELLED.
        private List<CategoryBookingDTO> items;
    }
}
