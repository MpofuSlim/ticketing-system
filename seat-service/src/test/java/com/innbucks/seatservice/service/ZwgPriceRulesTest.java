package com.innbucks.seatservice.service;

import com.innbucks.seatservice.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** TIC-180: what an own ZWG price may be. */
class ZwgPriceRulesTest {

    @Test
    void none_staysNone() {
        assertThat(SeatCategoryService.cleanZwgPrice(null)).isNull();
    }

    @Test
    void aGoodPrice_isKeptAtTwoDecimals() {
        assertThat(SeatCategoryService.cleanZwgPrice(new BigDecimal("300"))).isEqualTo(new BigDecimal("300.00"));
        assertThat(SeatCategoryService.cleanZwgPrice(new BigDecimal("3E+2"))).isEqualTo(new BigDecimal("300.00"));
        assertThat(SeatCategoryService.cleanZwgPrice(new BigDecimal("12.500"))).isEqualTo(new BigDecimal("12.50"));
        assertThat(SeatCategoryService.cleanZwgPrice(new BigDecimal("99999999.99"))).isEqualByComparingTo("99999999.99");
    }

    @Test
    void zeroNegativeTooPreciseOrTooLarge_isRefused() {
        assertThatThrownBy(() -> SeatCategoryService.cleanZwgPrice(BigDecimal.ZERO))
                .isInstanceOf(BadRequestException.class).hasMessage("The ZWG price must be greater than 0.");
        assertThatThrownBy(() -> SeatCategoryService.cleanZwgPrice(new BigDecimal("-1")))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SeatCategoryService.cleanZwgPrice(new BigDecimal("1.001")))
                .isInstanceOf(BadRequestException.class).hasMessage("The ZWG price can have at most 2 decimals.");
        assertThatThrownBy(() -> SeatCategoryService.cleanZwgPrice(new BigDecimal("100000000")))
                .isInstanceOf(BadRequestException.class).hasMessage("The ZWG price is too large.");
    }
}
