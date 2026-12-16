package innbucks.paymentservice.util;

import java.util.Locale;

/**
 * The name a BUYER reads for a currency (TIC-181): ZWG is "ZiG", the name
 * Zimbabweans use; every other code is itself. Only for text a person reads
 * (a refusal's message); every API field, request value, ledger column and
 * partner wire value keeps the ISO code.
 *
 * <p>booking-service has its own copy ({@code Money.label}): services share no
 * code, so change them together.
 */
public final class CurrencyLabels {

    private CurrencyLabels() {
    }

    public static String forBuyer(String currency) {
        String code = currency == null ? "" : currency.trim().toUpperCase(Locale.ROOT);
        if ("ZWG".equals(code) || "ZIG".equals(code)) {
            return "ZiG";
        }
        return code;
    }
}
