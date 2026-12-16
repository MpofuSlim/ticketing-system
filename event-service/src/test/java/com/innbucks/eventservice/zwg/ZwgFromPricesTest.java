package com.innbucks.eventservice.zwg;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Which events of a page get a ZiG "from" price (TIC-181), and the rate read once per page. */
class ZwgFromPricesTest {

    private final LoyaltyExchangeRateClient rates = mock(LoyaltyExchangeRateClient.class);

    @SuppressWarnings("unchecked")
    private ZwgFromPrices service() {
        ObjectProvider<LoyaltyExchangeRateClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(rates);
        return new ZwgFromPrices(provider);
    }

    @Test
    void eachEventByItsSetting_theOfficialRateReadOncePerPage() {
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Rate("ZWG", new BigDecimal("26.83"),
                UUID.randomUUID(), Instant.parse("2026-12-01T06:00:00Z"), "ADMIN"));
        UUID own = UUID.randomUUID();
        UUID official1 = UUID.randomUUID();
        UUID official2 = UUID.randomUUID();
        UUID usdOnly = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        Map<UUID, String> page = new LinkedHashMap<>();
        page.put(own, "OWN_PRICES");
        page.put(official1, "OFFICIAL_RATE");
        page.put(official2, "official_rate");
        page.put(usdOnly, null);
        page.put(unknown, "SOMETHING_NEW");

        Map<UUID, ZwgFromPrice> found = service().forEvents(page);

        assertThat(found).containsOnlyKeys(own, official1, official2);
        assertThat(found.get(own).ownPricesMode()).isTrue();
        assertThat(found.get(official1).convert(new BigDecimal("10.00"), new BigDecimal("10.00"), null))
                .isEqualByComparingTo("268.00");
        verify(rates, times(1)).rateFor("ZWG");
    }

    @Test
    void noRateOrNoAnswer_leavesTheOfficialRateEventsOut_andNeverThrows() {
        UUID official = UUID.randomUUID();
        UUID own = UUID.randomUUID();
        Map<UUID, String> page = new LinkedHashMap<>();
        page.put(official, "OFFICIAL_RATE");
        page.put(own, "OWN_PRICES");

        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.NoRate("ZWG"));
        assertThat(service().forEvents(page)).containsOnlyKeys(own);
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Unavailable("503"));
        assertThat(service().forEvents(page)).containsOnlyKeys(own);
        when(rates.rateFor("ZWG")).thenThrow(new IllegalStateException("boom"));
        assertThat(service().forEvents(page)).containsOnlyKeys(own);
    }

    @Test
    void aPageWithNoOfficialRateEvent_neverAsksForTheRate() {
        Map<UUID, String> page = new LinkedHashMap<>();
        page.put(UUID.randomUUID(), "OWN_PRICES");
        page.put(UUID.randomUUID(), null);
        service().forEvents(page);
        verify(rates, never()).rateFor("ZWG");
    }
}
