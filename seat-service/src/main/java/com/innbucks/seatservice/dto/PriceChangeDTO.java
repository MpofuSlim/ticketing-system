package com.innbucks.seatservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** One entry of a category's price history ({@code GET /seat-categories/{id}/price-history}). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "PriceChange")
public class PriceChangeDTO {

    @Schema(example = "4b6d8f0a-1c2e-4a5b-9c7d-0e1f2a3b4c5d")
    private UUID id;

    @Schema(example = "TIERS_CHANGED",
            description = "CREATED: the category was created. PRICE_CHANGED: the full price moved. "
                    + "TIERS_CHANGED: the price tiers were replaced. FARES_CHANGED: the fares were replaced "
                    + "(faresBefore / faresAfter). ZWG_PRICE_CHANGED: the own ZWG price was set, changed or removed "
                    + "(TIC-180); oldPrice / newPrice are then ZWG amounts, null meaning none.")
    private String changeType;

    @Schema(example = "150.00", nullable = true, description = "The full price before; null on CREATED and TIERS_CHANGED.")
    private BigDecimal oldPrice;

    @Schema(example = "160.00", nullable = true,
            description = "The full price after (on CREATED, the price it was created at); null on TIERS_CHANGED.")
    private BigDecimal newPrice;

    @Schema(nullable = true, description = "The tiers before, as they were; null on CREATED and PRICE_CHANGED.")
    private List<Tier> tiersBefore;

    @Schema(nullable = true, description = "The tiers after (on CREATED, the ones it was created with); "
            + "null on PRICE_CHANGED.")
    private List<Tier> tiersAfter;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    @Schema(nullable = true, description = "FARES_CHANGED only (TIC-75): the fares before, as they were. Absent "
            + "on every other change.")
    private List<Fare> faresBefore;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    @Schema(nullable = true, description = "FARES_CHANGED only (TIC-75): the fares after. Absent on every other "
            + "change.")
    private List<Fare> faresAfter;

    @Schema(example = "7a1c3e5f-2b4d-4f6a-8c0e-1a2b3c4d5e6f", nullable = true,
            description = "Who made the change. The organizer reads their own uuid, or \"InnBucks\" for a "
                    + "change InnBucks staff made; SUPER_ADMIN reads the organizer's uuid or the admin's email.")
    private String changedBy;

    @Schema(example = "true", nullable = true,
            description = "Whether the event's organizer made the change (false: InnBucks staff did). Null when "
                    + "it cannot be said: no author was recorded, or, for SUPER_ADMIN only, the event could not "
                    + "be read (deleted, or event-service unreachable).")
    private Boolean changedByOrganizer;

    @Schema(example = "2026-09-02T10:15:00+02:00", description = "When, at the market's offset.")
    private LocalDateTime changedAt;

    /** One tier's terms as they were at the change. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(name = "PriceChangeTier")
    public static class Tier {
        @Schema(example = "Early bird")
        private String name;
        @Schema(example = "100.00")
        private BigDecimal price;
        @Schema(example = "2026-09-01T00:00:00+02:00", nullable = true)
        private LocalDateTime startsAt;
        @Schema(example = "2026-09-08T23:59:59+02:00", nullable = true)
        private LocalDateTime endsAt;
        @Schema(example = "100", nullable = true)
        private Integer quantity;
        @Schema(example = "4", nullable = true)
        private Integer maxPerCustomer;
        @Schema(example = "true")
        private boolean refundsReopen;
    }

    /** One fare's terms as they were at the change (TIC-75). */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(name = "PriceChangeFare")
    public static class Fare {
        @Schema(example = "CHILD")
        private String fareType;
        @Schema(example = "Child")
        private String name;
        @Schema(example = "PERCENT", nullable = true)
        private String priceMode;
        @Schema(example = "10.00", nullable = true)
        private BigDecimal amount;
        @Schema(example = "50", nullable = true)
        private Integer percent;
    }
}
