package com.innbucks.eventservice.zwg;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Which events of a page get a ZiG "from" price, and how (TIC-181): an event
 * whose {@code zwgPricing} is OWN_PRICES converts at each ticket type's own
 * ZWG price; OFFICIAL_RATE at InnBucks' official rate, read ONCE per page
 * (and kept 30 s by the client) and only when the page holds such an event.
 * Best-effort and never throws: no rate, or InnRewards not answering, leaves
 * those events without a ZiG figure; the page still serves.
 */
@Slf4j
@Component
public class ZwgFromPrices {

    static final String OWN_PRICES = "OWN_PRICES";
    static final String OFFICIAL_RATE = "OFFICIAL_RATE";

    private final ObjectProvider<LoyaltyExchangeRateClient> rates;

    public ZwgFromPrices(ObjectProvider<LoyaltyExchangeRateClient> rates) {
        this.rates = rates;
    }

    /** {@code zwgPricingByEvent}: each event's setting (null = USD only). Events with no ZiG figure are absent. */
    public Map<UUID, ZwgFromPrice> forEvents(Map<UUID, String> zwgPricingByEvent) {
        Map<UUID, ZwgFromPrice> out = new LinkedHashMap<>();
        if (zwgPricingByEvent == null || zwgPricingByEvent.isEmpty()) {
            return out;
        }
        ZwgFromPrice official = null;
        boolean rateAsked = false;
        for (Map.Entry<UUID, String> e : zwgPricingByEvent.entrySet()) {
            String mode = e.getValue() == null ? null : e.getValue().trim().toUpperCase(Locale.ROOT);
            if (e.getKey() == null || mode == null) {
                continue;
            }
            if (OWN_PRICES.equals(mode)) {
                out.put(e.getKey(), ZwgFromPrice.ownPrices());
            } else if (OFFICIAL_RATE.equals(mode)) {
                if (!rateAsked) {
                    rateAsked = true;
                    official = officialRate();
                }
                if (official != null) {
                    out.put(e.getKey(), official);
                }
            }
            // A setting this build does not know: no ZiG figure (fail closed, as a booking does).
        }
        return out;
    }

    private ZwgFromPrice officialRate() {
        try {
            LoyaltyExchangeRateClient client = rates == null ? null : rates.getIfAvailable();
            if (client == null) {
                return null;
            }
            LoyaltyExchangeRateClient.Answer answer = client.rateFor("ZWG");
            if (answer instanceof LoyaltyExchangeRateClient.Rate rate) {
                return ZwgFromPrice.officialRate(rate.ratePerUsd());
            }
            return null;
        } catch (RuntimeException ex) {
            log.warn("ZiG from-price left out, rate read failed reason={}", ex.toString());
            return null;
        }
    }
}
