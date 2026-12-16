package com.innbucks.bookingservice.zwg;

import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.exception.ApiProblemException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The decisions a ZWG booking needs BEFORE its claim transaction opens
 * (TIC-180): whether ZWG is offered at all, on this event, for these ticket
 * types, and at what rate. Everything here runs with no transaction open; the
 * rate is the one remote call.
 *
 * <p>Every message here is read by a buyer, so it names the currency "ZiG",
 * never the ISO code "ZWG" (TIC-181); the request's {@code currency} value and
 * every API field stay {@code ZWG}.
 *
 * <p>Refusals, all before anything is held:
 * <ul>
 *   <li>the switch is off, or the event sells in USD only: 409
 *       {@value #CURRENCY_NOT_OFFERED} "This event sells in USD only.";</li>
 *   <li>own prices, a ticket type with no ZWG price: 409
 *       {@value #CURRENCY_NOT_OFFERED}, the type named, {@code data.categoryId};</li>
 *   <li>official rate, InnRewards has no rate in force: 409
 *       {@value #CURRENCY_NOT_OFFERED} "ZiG isn't available for this event right
 *       now. Please pay in USD.";</li>
 *   <li>official rate, InnRewards could not be asked: 503 {@code TRY_AGAIN}.</li>
 * </ul>
 */
@Slf4j
@Component
public class ZwgCheckout {

    public static final String CURRENCY_NOT_OFFERED = "CURRENCY_NOT_OFFERED";
    public static final String USD_ONLY_MESSAGE = "This event sells in USD only.";
    public static final String NO_RATE_MESSAGE = "ZiG isn't available for this event right now. Please pay in USD.";
    public static final String RATE_UNCHECKED_MESSAGE = "We couldn't check the ZiG rate just now. Please try again.";
    static final String TRY_AGAIN = "TRY_AGAIN";

    private final ZwgProperties properties;
    private final LoyaltyExchangeRateClient rates;
    private final String cellCurrency;

    public ZwgCheckout(ZwgProperties properties, LoyaltyExchangeRateClient rates,
                       @Value("${innbucks.currency:USD}") String cellCurrency) {
        this.properties = properties;
        this.rates = rates;
        this.cellCurrency = normalizeCell(cellCurrency);
    }

    public boolean enabled() {
        return properties != null && properties.isEnabled();
    }

    public String cellCurrency() {
        return cellCurrency;
    }

    static String normalizeCell(String currency) {
        return currency == null || currency.isBlank() ? "USD" : currency.trim().toUpperCase(Locale.ROOT);
    }

    /** 409 "This event sells in USD only." */
    public static ApiProblemException usdOnly() {
        return new ApiProblemException(HttpStatus.CONFLICT, CURRENCY_NOT_OFFERED, USD_ONLY_MESSAGE, Map.of());
    }

    /**
     * How this ZWG booking is priced, or a refusal. {@code categoryById} holds
     * every ticket type the booking names, as seat-service answered them.
     */
    public ZwgPrices resolve(EventSalesWindowDTO window, Map<UUID, CategoryLookupDTO> categoryById) {
        if (!enabled()) {
            throw usdOnly();
        }
        String mode = window == null || window.getZwgPricing() == null ? null
                : window.getZwgPricing().trim().toUpperCase(Locale.ROOT);
        if (ZwgPrices.OWN_PRICES.equals(mode)) {
            ZwgPrices own = ZwgPrices.ownPrices();
            for (Map.Entry<UUID, CategoryLookupDTO> e : categoryById.entrySet()) {
                if (!own.offers(e.getValue())) {
                    String name = e.getValue() == null || e.getValue().getName() == null ? "This ticket type"
                            : "\"" + e.getValue().getName() + "\"";
                    log.info("ZWG booking refused, ticket type has no ZWG price categoryId={}", e.getKey());
                    throw new ApiProblemException(HttpStatus.CONFLICT, CURRENCY_NOT_OFFERED,
                            name + " isn't sold in ZiG. Pay in USD or choose another ticket type.",
                            Map.of("categoryId", e.getKey()));
                }
            }
            return own;
        }
        if (ZwgPrices.OFFICIAL_RATE.equals(mode)) {
            LoyaltyExchangeRateClient.Answer answer = rates == null
                    ? new LoyaltyExchangeRateClient.Unavailable("no_client") : rates.rateFor(ZwgPrices.ZWG);
            if (answer instanceof LoyaltyExchangeRateClient.Rate rate) {
                return ZwgPrices.officialRate(rate.ratePerUsd(), rate.rateId());
            }
            if (answer instanceof LoyaltyExchangeRateClient.NoRate) {
                throw new ApiProblemException(HttpStatus.CONFLICT, CURRENCY_NOT_OFFERED, NO_RATE_MESSAGE,
                        Map.of());
            }
            throw new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, TRY_AGAIN, RATE_UNCHECKED_MESSAGE,
                    Map.of());
        }
        // Null (USD only) or a setting this build does not know: fail closed.
        throw usdOnly();
    }

    /** ZWG as offered to a buyer right now: the prices, and the official rate's start (null at own prices). */
    public record Offered(ZwgPrices prices, java.time.Instant rateEffectiveFrom) {
    }

    /**
     * The ZWG prices a buyer is SHOWN for an event (the public quote), or empty
     * when ZWG is not offered right now: the switch is off, the event sells in
     * USD only, or (official rate) there is no rate or it could not be asked.
     * Never throws: a quote never fails because ZWG cannot be offered.
     */
    public Optional<Offered> forQuote(String zwgPricing) {
        if (!enabled() || zwgPricing == null) {
            return Optional.empty();
        }
        String mode = zwgPricing.trim().toUpperCase(Locale.ROOT);
        if (ZwgPrices.OWN_PRICES.equals(mode)) {
            return Optional.of(new Offered(ZwgPrices.ownPrices(), null));
        }
        if (ZwgPrices.OFFICIAL_RATE.equals(mode) && rates != null) {
            LoyaltyExchangeRateClient.Answer answer = rates.rateFor(ZwgPrices.ZWG);
            if (answer instanceof LoyaltyExchangeRateClient.Rate rate) {
                return Optional.of(new Offered(ZwgPrices.officialRate(rate.ratePerUsd(), rate.rateId()),
                        rate.effectiveFrom()));
            }
        }
        return Optional.empty();
    }
}
