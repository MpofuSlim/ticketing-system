package com.innbucks.bookingservice.util;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * An amount as a buyer reads it: {@code $0.40} in a US-dollar cell, and the
 * currency's buyer label in front of anything else ({@code ZiG 12.50}),
 * because "$" alone would claim dollars for a currency that is not.
 *
 * <p><b>Buyers read "ZiG", never the ISO code "ZWG" (TIC-181).</b> The API's
 * {@code currency} fields, request values, reports and CSV keep the code;
 * only text a person reads goes through {@link #label}. payment-service has
 * its own copy of the label ({@code CurrencyLabels}): change them together.
 *
 * <p>For what we SEND people (the WhatsApp ticket caption, the receipt email,
 * the ticket page). API responses keep their bare decimals: clients format
 * those themselves, and a symbol in a number field would break them.
 *
 * <p>Plain ASCII on purpose: the notification API has refused typographic
 * characters, and a WhatsApp template variable must stay one simple line.
 */
public final class Money {

    private Money() {
    }

    /** ISO code -> the name a buyer reads: ZWG (or ZIG) is "ZiG", any other code is itself, upper-cased. */
    public static String label(String currency) {
        String code = currency == null ? "" : currency.trim().toUpperCase(Locale.ROOT);
        if ("ZWG".equals(code) || "ZIG".equals(code)) {
            return "ZiG";
        }
        return code;
    }

    /** {@code $0.40}, {@code ZiG 12.50}, or the bare amount when no currency is set. */
    public static String display(BigDecimal amount, String currency) {
        if (amount == null) {
            return "";
        }
        String plain = amount.toPlainString();
        String code = currency == null ? "" : currency.trim().toUpperCase(Locale.ROOT);
        if (code.isEmpty()) {
            return plain;
        }
        if ("USD".equals(code)) {
            return amount.signum() < 0 ? "-$" + amount.negate().toPlainString() : "$" + plain;
        }
        return label(code) + " " + plain;
    }
}
