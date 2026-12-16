package innbucks.paymentservice.service;

import innbucks.paymentservice.service.InnbucksPaymentService.InvalidPaymentRequestException;
import innbucks.paymentservice.util.CurrencyLabels;

import java.util.Locale;

/**
 * A rail that cannot take the order's currency (TIC-181): the InnBucks code and
 * the ZimSwitch card (they settle in the cell currency only), EcoCash (its
 * allow-list), and a Paynow rail with no integration for it. Always a 422 from
 * the service, which {@code POST /payments} answers as a 400 carrying
 * {@code data.errorCode} {@value #ERROR_CODE} and {@code data.currency} (the
 * order's ISO code), so a client offers another method without reading the
 * message.
 *
 * <p>It IS an {@link InvalidPaymentRequestException}, so every other caller
 * keeps catching it as before. "Not available on this deployment" (a 503,
 * nothing the buyer can change) is never this exception.
 */
public class CurrencyNotAcceptedException extends InvalidPaymentRequestException {

    public static final String ERROR_CODE = "CURRENCY_NOT_ACCEPTED";

    private final String currency;

    /**
     * @param methodLabel the method as the buyer knows it ("InnBucks", "Card", "EcoCash", "OneMoney")
     * @param currency    the order's currency (any case; kept as the upper-cased ISO code)
     */
    public CurrencyNotAcceptedException(String methodLabel, String currency) {
        super(methodLabel + " cannot take payment in " + CurrencyLabels.forBuyer(currency)
                + " — please use another payment method", 422);
        this.currency = currency == null ? null : currency.trim().toUpperCase(Locale.ROOT);
    }

    /** The order's currency as its ISO code ({@code ZWG}), never the buyer label. */
    public String getCurrency() {
        return currency;
    }
}
