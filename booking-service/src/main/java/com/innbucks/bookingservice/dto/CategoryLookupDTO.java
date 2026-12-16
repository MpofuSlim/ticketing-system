package com.innbucks.bookingservice.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Capacity + pricing of a seat category, fetched from seat-service's
 * {@code GET /seat-categories/{id}}. Mirrors seat-service's
 * {@code CategoryCapacityDTO} wire shape. Used by booking-service to:
 * <ul>
 *   <li>seed its per-category inventory counter from {@code totalSeats},</li>
 *   <li>price each ticket from {@code price} and {@code priceTiers}
 *       ({@code PriceTierAllocator}),</li>
 *   <li>validate the category belongs to the event being booked
 *       ({@code eventId}).</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CategoryLookupDTO {
    private UUID seatCategoryId;
    private UUID eventId;
    private String name;
    /** The full price, charged once every tier has closed. */
    private BigDecimal price;
    /** The category's price tiers in the order they apply; null or empty when it has none. */
    private List<PriceTier> priceTiers;
    private Integer totalSeats;
    private Integer availableSeats;
    /** What a booking made now pays (the open tier, else the full price), as seat-service's listing reports it. */
    private BigDecimal currentPrice;
    /** The open tier's name; null at the full price. */
    private String currentTierName;
    /** The category's add-ons (seat-service V12), in display order; null or empty when none. */
    private List<AddOn> addOns;
    /** The fares the category offers besides the standard one (seat-service V13, TIC-75); null or empty when none. */
    private List<Fare> fares;
    /**
     * The ticket type's own ZWG full price (seat-service V14, TIC-180), 2
     * decimals; null = no own ZWG price. {@code price} stays the USD full price.
     * Read only on an event that sells at its own ZWG prices.
     */
    private BigDecimal zwgPrice;

    /**
     * One fare's terms. CHILD / CONCESSION / DISABILITY: {@code priceMode}
     * FIXED (an {@code amount}) or PERCENT (a {@code percent} of the price
     * after the tier). INFANT: free, no price fields, takes no place.
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Fare {
        private String fareType;
        private String name;
        private String priceMode;
        private BigDecimal amount;
        private Integer percent;
    }

    /** One add-on's terms. {@code maxQuantity} null = no limit beyond one per ticket. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AddOn {
        private UUID id;
        private String name;
        private BigDecimal price;
        private Integer maxQuantity;
    }

    /**
     * One tier's terms. {@code endsAt} is a string because seat-service
     * renders it as {@code Z} for a service caller but could render the market
     * offset; {@code PriceTierAllocator} reads either.
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PriceTier {
        private UUID id;
        private String name;
        private BigDecimal price;
        private String startsAt;
        private String endsAt;
        private Integer quantity;
        /** Tickets one buyer may hold at this tier; null = no cap. */
        private Integer maxPerCustomer;
        /** Whether a refunded ticket frees its place in the quantity; null = true. */
        private Boolean refundsReopen;

        public boolean reopensOnRefund() {
            return refundsReopen == null || refundsReopen;
        }
    }
}
