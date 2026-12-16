package com.innbucks.eventservice.zwg;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * How a ticket type's USD price reads in ZiG on an event card (TIC-181): the
 * ZiG "from" price. Pure, no I/O.
 *
 * <p><b>The rounding rule exists twice, on purpose</b>: here, for display, and
 * in booking-service's {@code ZwgPrices.Rule.convert}, which prices a ZWG
 * booking (TIC-180). Services share no code: change the two together, or a
 * card promises a price the booking does not charge.
 * <ul>
 *   <li>own prices: the ticket type's ratio {@code zwgPrice / USD full price}
 *       (multiplied before dividing, never rounded first); at the USD full
 *       price exactly the organizer's {@code zwgPrice}; a type with no
 *       {@code zwgPrice} (or a USD price of 0) is not sold in ZiG;</li>
 *   <li>official rate: USD x InnBucks' official rate;</li>
 *   <li>every derived amount HALF_UP to a whole ZiG, at least 1 when the USD
 *       amount is above zero; zero stays zero; scale 2.</li>
 * </ul>
 */
public final class ZwgFromPrice {

    private static final BigDecimal ONE_ZIG = new BigDecimal("1.00");
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY);

    private final BigDecimal ratePerUsd;

    private ZwgFromPrice(BigDecimal ratePerUsd) {
        this.ratePerUsd = ratePerUsd;
    }

    /** Each ticket type at its own ZWG price. */
    public static ZwgFromPrice ownPrices() {
        return new ZwgFromPrice(null);
    }

    /** USD x {@code ratePerUsd} (ZWG for 1 USD). */
    public static ZwgFromPrice officialRate(BigDecimal ratePerUsd) {
        if (ratePerUsd == null || ratePerUsd.signum() <= 0) {
            throw new IllegalArgumentException("ratePerUsd must be above zero");
        }
        return new ZwgFromPrice(ratePerUsd);
    }

    public boolean ownPricesMode() {
        return ratePerUsd == null;
    }

    /** Whether a ticket type with this USD full price and own ZWG price is sold in ZiG. */
    public boolean offers(BigDecimal usdFullPrice, BigDecimal zwgPrice) {
        if (!ownPricesMode()) {
            return true;
        }
        return zwgPrice != null && zwgPrice.signum() > 0 && usdFullPrice != null && usdFullPrice.signum() > 0;
    }

    /**
     * {@code usd} of a ticket type in ZiG; call only for one this {@link #offers}.
     * Null stays null.
     */
    public BigDecimal convert(BigDecimal usd, BigDecimal usdFullPrice, BigDecimal zwgPrice) {
        if (usd == null) {
            return null;
        }
        if (usd.signum() == 0) {
            return ZERO;
        }
        BigDecimal whole;
        if (ownPricesMode()) {
            Objects.requireNonNull(zwgPrice, "zwgPrice");
            if (usd.compareTo(usdFullPrice) == 0) {
                return zwgPrice.setScale(2, RoundingMode.HALF_UP);
            }
            whole = usd.multiply(zwgPrice).divide(usdFullPrice, 0, RoundingMode.HALF_UP);
        } else {
            whole = usd.multiply(ratePerUsd).setScale(0, RoundingMode.HALF_UP);
        }
        if (usd.signum() > 0 && whole.signum() <= 0) {
            return ONE_ZIG;
        }
        return whole.setScale(2, RoundingMode.UNNECESSARY);
    }
}
