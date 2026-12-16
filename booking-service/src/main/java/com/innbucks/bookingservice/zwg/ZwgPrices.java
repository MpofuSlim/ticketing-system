package com.innbucks.bookingservice.zwg;

import com.innbucks.bookingservice.dto.BookingAddOnDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * How a booking's USD prices become ZWG prices (TIC-180). Pure: no I/O, no
 * clock, so every rule is pinned by a unit test ({@code ZwgPricesTest}).
 *
 * <p>Owner decisions (2026-12-16):
 * <ul>
 *   <li><b>Own prices</b> ({@value #OWN_PRICES}): each ticket type has one ZWG
 *       full price. Its ratio, {@code zwgPrice / USD full price}, carries every
 *       other amount of that ticket type into ZWG: price tiers, fares, add-ons
 *       and a promo code's discount. The full price itself is the organizer's
 *       number exactly (never re-derived through the ratio).</li>
 *   <li><b>Official rate</b> ({@value #OFFICIAL_RATE}): InnRewards' platform
 *       rate, ZWG = USD x rate.</li>
 *   <li>Every derived amount is rounded HALF_UP to a whole ZiG and is never
 *       below 1 ZiG when the USD amount is above zero (a paid ticket never
 *       becomes free); zero stays zero (an infant on a lap). Kept at scale 2,
 *       like every amount on a booking.</li>
 * </ul>
 *
 * <p>The ZWG amounts are worked out from the USD ones AFTER every USD rule has
 * run (tiers under the stock lock, fares, the promo code, add-on limits), so
 * a ZWG booking is priced by exactly the same rules as a USD one and differs
 * only in the currency of the numbers stored. The quote endpoint uses the same
 * converter, so what a buyer is shown is what they are charged.
 */
public final class ZwgPrices {

    public static final String ZWG = "ZWG";
    public static final String OFFICIAL_RATE = "OFFICIAL_RATE";
    public static final String OWN_PRICES = "OWN_PRICES";

    private static final BigDecimal ONE_ZIG = new BigDecimal("1.00");
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY);

    private final String mode;
    private final BigDecimal ratePerUsd;
    private final UUID rateId;

    private ZwgPrices(String mode, BigDecimal ratePerUsd, UUID rateId) {
        this.mode = mode;
        this.ratePerUsd = ratePerUsd;
        this.rateId = rateId;
    }

    /** Each ticket type at its own ZWG price. */
    public static ZwgPrices ownPrices() {
        return new ZwgPrices(OWN_PRICES, null, null);
    }

    /** USD x {@code ratePerUsd} (ZWG per 1 USD), InnRewards' official rate {@code rateId}. */
    public static ZwgPrices officialRate(BigDecimal ratePerUsd, UUID rateId) {
        if (ratePerUsd == null || ratePerUsd.signum() <= 0) {
            throw new IllegalArgumentException("ratePerUsd must be above zero");
        }
        return new ZwgPrices(OFFICIAL_RATE, ratePerUsd, rateId);
    }

    /** {@value #OWN_PRICES} or {@value #OFFICIAL_RATE}. */
    public String mode() {
        return mode;
    }

    /** The official rate used; null at own prices. */
    public BigDecimal ratePerUsd() {
        return ratePerUsd;
    }

    /** InnRewards' id of the official rate used; null at own prices. */
    public UUID rateId() {
        return rateId;
    }

    public boolean ownPricesMode() {
        return OWN_PRICES.equals(mode);
    }

    /**
     * Whether this ticket type can be sold in ZWG: always at the official rate;
     * at own prices only with a ZWG price, and a USD full price above zero (the
     * ratio is undefined without one).
     */
    public boolean offers(CategoryLookupDTO category) {
        if (category == null) {
            return false;
        }
        if (!ownPricesMode()) {
            return true;
        }
        return category.getZwgPrice() != null && category.getZwgPrice().signum() > 0
                && category.getPrice() != null && category.getPrice().signum() > 0;
    }

    /** The conversion rule for one ticket type; call only for one this {@link #offers}. */
    public Rule forCategory(CategoryLookupDTO category) {
        if (!offers(category)) {
            throw new IllegalStateException("ticket type not sold in ZWG");
        }
        return ownPricesMode()
                ? new Rule(category.getPrice(), category.getZwgPrice(), null)
                : new Rule(null, null, ratePerUsd);
    }

    /** One ticket type's conversion. */
    public static final class Rule {
        private final BigDecimal usdFullPrice;
        private final BigDecimal zwgFullPrice;
        private final BigDecimal rate;

        private Rule(BigDecimal usdFullPrice, BigDecimal zwgFullPrice, BigDecimal rate) {
            this.usdFullPrice = usdFullPrice;
            this.zwgFullPrice = zwgFullPrice;
            this.rate = rate;
        }

        /**
         * A USD amount of this ticket type in ZWG: 0 stays 0.00; at own prices
         * the USD full price is exactly the ZWG price; anything else is
         * {@code usd x ratio} HALF_UP to a whole ZiG, at least 1. Null stays null.
         */
        public BigDecimal convert(BigDecimal usd) {
            if (usd == null) {
                return null;
            }
            if (usd.signum() == 0) {
                return ZERO;
            }
            BigDecimal whole;
            if (rate == null) {
                if (usd.compareTo(usdFullPrice) == 0) {
                    return zwgFullPrice.setScale(2, RoundingMode.HALF_UP);
                }
                // usd x (zwg / usdFull), divided last so the ratio is never rounded first.
                whole = usd.multiply(zwgFullPrice).divide(usdFullPrice, 0, RoundingMode.HALF_UP);
            } else {
                whole = usd.multiply(rate).setScale(0, RoundingMode.HALF_UP);
            }
            if (usd.signum() > 0 && whole.signum() <= 0) {
                return ONE_ZIG;
            }
            return whole.setScale(2, RoundingMode.UNNECESSARY);
        }

        /**
         * A promo code's discount on one ticket of this type in ZWG: the ZWG
         * price before the discount minus the ZWG price after it, each worked
         * out by {@link #convert} from the USD amount. This is what a ZWG
         * booking takes off the ticket ({@link ZwgPrices#convert}) and what the
         * public promo check shows (TIC-181): one function, so the two never
         * disagree. Null when there is no USD discount.
         */
        public BigDecimal discountOf(BigDecimal usdBeforeDiscount, BigDecimal usdDiscount) {
            if (usdDiscount == null) {
                return null;
            }
            return convert(usdBeforeDiscount).subtract(convert(usdBeforeDiscount.subtract(usdDiscount)));
        }
    }

    /**
     * One ticket as priced in USD: its price after tier and fare, BEFORE the
     * promo code ({@code usdBeforeDiscount}), the promo discount (null when
     * none) and its add-ons at their USD prices.
     */
    public record Line(UUID categoryId, BigDecimal usdBeforeDiscount, BigDecimal usdDiscount,
                       List<BookingAddOnDTO> addOns) {
    }

    /**
     * A booking's amounts in ZWG, per ticket in request order: what each ticket
     * costs ({@code paid}), its discount (null when it had none in USD) and its
     * add-ons at their ZWG prices; and the booking's totals. {@code discountTotal}
     * is null when no ticket had a discount, {@code addOnsTotal} when there are
     * no add-ons, as on a USD booking.
     */
    public record Converted(List<BigDecimal> paid, List<BigDecimal> discounts,
                            List<List<BookingAddOnDTO>> addOns, BigDecimal total, BigDecimal discountTotal,
                            BigDecimal addOnsTotal) {
    }

    /**
     * Converts a booking's tickets. A ticket's ZWG price is the conversion of
     * what it costs in USD after the discount; its ZWG discount is the
     * conversion of its USD price before the discount minus that. Each add-on is
     * converted at its own ticket's ticket-type ratio.
     */
    public Converted convert(List<Line> lines, Map<UUID, CategoryLookupDTO> categories) {
        List<BigDecimal> paid = new ArrayList<>(lines.size());
        List<BigDecimal> discounts = new ArrayList<>(lines.size());
        List<List<BookingAddOnDTO>> addOns = new ArrayList<>(lines.size());
        BigDecimal total = ZERO;
        BigDecimal discountTotal = null;
        BigDecimal addOnsTotal = null;
        for (Line line : lines) {
            Rule rule = forCategory(Objects.requireNonNull(categories.get(line.categoryId()), "category"));
            BigDecimal before = line.usdBeforeDiscount();
            BigDecimal usdPaid = line.usdDiscount() == null ? before : before.subtract(line.usdDiscount());
            BigDecimal ticket = rule.convert(usdPaid);
            BigDecimal discount = rule.discountOf(before, line.usdDiscount());
            if (discount != null) {
                discountTotal = (discountTotal == null ? ZERO : discountTotal).add(discount);
            }
            paid.add(ticket);
            discounts.add(discount);
            total = total.add(ticket);
            List<BookingAddOnDTO> converted = new ArrayList<>();
            for (BookingAddOnDTO a : line.addOns() == null ? List.<BookingAddOnDTO>of() : line.addOns()) {
                BigDecimal price = rule.convert(a.getPrice());
                converted.add(BookingAddOnDTO.builder().addOnId(a.getAddOnId()).name(a.getName()).price(price)
                        .build());
                addOnsTotal = (addOnsTotal == null ? ZERO : addOnsTotal)
                        .add(price == null ? BigDecimal.ZERO : price);
            }
            addOns.add(List.copyOf(converted));
        }
        if (addOnsTotal != null) {
            total = total.add(addOnsTotal);
        }
        return new Converted(List.copyOf(paid), java.util.Collections.unmodifiableList(discounts),
                List.copyOf(addOns), total, discountTotal, addOnsTotal);
    }
}
