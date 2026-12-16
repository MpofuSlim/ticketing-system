package com.innbucks.eventservice.zwg;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The ZiG "from" price rounds exactly as a ZiG booking does (TIC-181). The
 * cases and figures are booking-service's {@code ZwgPricesTest} (TIC-180)
 * case for case: the rule exists in both services, and these numbers are the
 * contract between the two copies. Change both tests with both rules.
 */
class ZwgFromPriceTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void ownPrices_theFullPriceIsTheOrganizersNumberExactly() {
        ZwgFromPrice own = ZwgFromPrice.ownPrices();
        assertThat(own.convert(d("10.00"), d("10.00"), d("300.50")).toPlainString()).isEqualTo("300.50");
        assertThat(own.convert(d("10"), d("10.00"), d("300.50")).scale()).isEqualTo(2);
    }

    @Test
    void ownPrices_followTheRatio_roundedToWholeZig() {
        ZwgFromPrice own = ZwgFromPrice.ownPrices();
        assertThat(own.convert(d("8.00"), d("10.00"), d("280.00")).toPlainString()).isEqualTo("224.00");
        assertThat(own.convert(d("0.33"), d("10.00"), d("280.00")).toPlainString()).isEqualTo("9.00");
        assertThat(own.convert(d("0.34"), d("10.00"), d("280.00")).toPlainString()).isEqualTo("10.00");
        // ratio 100 / 3, never rounded first
        assertThat(own.convert(d("1.00"), d("3.00"), d("100.00")).toPlainString()).isEqualTo("33.00");
        assertThat(own.convert(d("1.50"), d("3.00"), d("100.00")).toPlainString()).isEqualTo("50.00");
        assertThat(own.convert(d("0.045"), d("3.00"), d("100.00")).toPlainString()).isEqualTo("2.00");
    }

    @Test
    void aPaidAmountIsNeverBelowOneZig_andZeroStaysZero() {
        ZwgFromPrice own = ZwgFromPrice.ownPrices();
        assertThat(own.convert(d("0.01"), d("100.00"), d("10.00")).toPlainString()).isEqualTo("1.00");
        assertThat(own.convert(d("0.00"), d("100.00"), d("10.00")).toPlainString()).isEqualTo("0.00");
        assertThat(own.convert(null, d("100.00"), d("10.00"))).isNull();
        ZwgFromPrice official = ZwgFromPrice.officialRate(d("0.5"));
        assertThat(official.convert(d("0.01"), d("1"), null).toPlainString()).isEqualTo("1.00");
    }

    @Test
    void officialRate_isUsdTimesTheRate_roundedToWholeZig() {
        ZwgFromPrice official = ZwgFromPrice.officialRate(d("26.830000"));
        assertThat(official.convert(d("10.00"), d("10.00"), d("999.00")).toPlainString()).isEqualTo("268.00");
        assertThat(official.convert(d("8.00"), d("10.00"), null).toPlainString()).isEqualTo("215.00");
        assertThat(official.convert(d("5.00"), d("10.00"), null).toPlainString()).isEqualTo("134.00");
        assertThatThrownBy(() -> ZwgFromPrice.officialRate(BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ownPrices_offerOnlyATicketTypeWithAZwgPriceAndAUsdPrice() {
        ZwgFromPrice own = ZwgFromPrice.ownPrices();
        assertThat(own.offers(d("10.00"), d("280.00"))).isTrue();
        assertThat(own.offers(d("10.00"), null)).isFalse();
        assertThat(own.offers(d("0.00"), d("280.00"))).isFalse();
        assertThat(ZwgFromPrice.officialRate(d("26.83")).offers(d("10.00"), null)).isTrue();
    }
}
