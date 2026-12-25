package com.innbucks.seatservice.config;

import java.math.BigDecimal;

/**
 * The largest decimal number a request may carry, checked as the body is read
 * and before any arithmetic.
 *
 * <p>Every {@link BigDecimal} in a request body is held to
 * {@value #MAX_INTEGER_DIGITS} digits before the point and
 * {@value #MAX_DECIMAL_PLACES} after, trailing zeros included: far above any real
 * price (the columns are {@code NUMERIC(10,2)}), and it bounds what any later
 * rounding or comparison can cost.
 *
 * <p>The same bound as InnRewards' class of this name (FC-81); change them
 * together.
 */
public final class RequestNumberBounds {

    /** Digits before the decimal point: the value is below {@code 10^12}. */
    public static final int MAX_INTEGER_DIGITS = 12;

    /** Decimal places as written, trailing zeros included. */
    public static final int MAX_DECIMAL_PLACES = 18;

    /** What the field is told. */
    public static final String MESSAGE = "Must be smaller than 1000000000000, with at most 18 decimal places.";

    private RequestNumberBounds() {
    }

    /** Two int reads and a subtraction: never rounds, strips or compares the value. */
    public static boolean withinBounds(BigDecimal value) {
        if (value == null) {
            return true;
        }
        int scale = value.scale();
        // precision - scale is the number of digits before the point; widened,
        // because the scale can be any int.
        return scale <= MAX_DECIMAL_PLACES && (long) value.precision() - (long) scale <= MAX_INTEGER_DIGITS;
    }
}
