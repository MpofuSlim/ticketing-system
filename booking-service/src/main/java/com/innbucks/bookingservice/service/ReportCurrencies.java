package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.entity.Booking;

import java.util.Comparator;
import java.util.Locale;

/**
 * The one rule every report and invoice follows since bookings can be paid in
 * ZWG (TIC-180): money is grouped by the currency it was paid in, and amounts
 * in different currencies are never added together. The cell's own currency
 * ({@code innbucks.currency}, USD) always comes first, the others after it in
 * code order; a booking made before V50 has no currency of its own and is the
 * cell's.
 */
public final class ReportCurrencies {

    private ReportCurrencies() {
    }

    /** The cell currency as configured, USD when blank. */
    public static String cell(String configured) {
        return configured == null || configured.isBlank() ? "USD" : configured.strip().toUpperCase(Locale.ROOT);
    }

    /** The booking's currency, the cell's for a row made before V50. */
    public static String of(Booking b, String cell) {
        return normalize(b.currencyOr(cell), cell);
    }

    /** A stored currency, upper case; blank or null = the cell's. */
    public static String normalize(String currency, String cell) {
        return currency == null || currency.isBlank() ? cell : currency.strip().toUpperCase(Locale.ROOT);
    }

    /** The cell's currency first, then the others by code. */
    public static Comparator<String> order(String cell) {
        return Comparator.comparing((String c) -> !c.equals(cell)).thenComparing(Comparator.naturalOrder());
    }
}
