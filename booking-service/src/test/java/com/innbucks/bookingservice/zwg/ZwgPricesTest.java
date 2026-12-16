package com.innbucks.bookingservice.zwg;

import com.innbucks.bookingservice.dto.BookingAddOnDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.service.TicketFares;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The ZWG conversion rule (TIC-180, owner decisions 2026-12-16): own prices
 * carry every amount of a ticket type by its zwgPrice / USD price ratio and
 * keep the full price exact; the official rate multiplies; every derived
 * amount is a whole ZiG, at least 1 when the USD amount is above zero.
 */
class ZwgPricesTest {

    private static final UUID VIP = UUID.randomUUID();
    private static final UUID GA = UUID.randomUUID();

    private static CategoryLookupDTO category(UUID id, String usd, String zwg) {
        return CategoryLookupDTO.builder().seatCategoryId(id).name("VIP").price(new BigDecimal(usd))
                .zwgPrice(zwg == null ? null : new BigDecimal(zwg)).build();
    }

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void ownPrices_theFullPriceIsTheOrganizersNumberExactly() {
        ZwgPrices.Rule rule = ZwgPrices.ownPrices().forCategory(category(VIP, "10.00", "300.50"));
        assertThat(rule.convert(d("10.00"))).isEqualByComparingTo("300.50");
        assertThat(rule.convert(d("10")).scale()).isEqualTo(2);
        assertThat(rule.convert(d("10.00")).toPlainString()).isEqualTo("300.50");
    }

    @Test
    void ownPrices_tiersFaresAddOnsAndDiscountsFollowTheRatio_roundedToWholeZig() {
        // ratio 280 / 10 = 28
        ZwgPrices.Rule rule = ZwgPrices.ownPrices().forCategory(category(VIP, "10.00", "280.00"));
        assertThat(rule.convert(d("8.00")).toPlainString()).isEqualTo("224.00");   // an early-bird tier
        assertThat(rule.convert(d("5.00")).toPlainString()).isEqualTo("140.00");   // a child at 50%
        assertThat(rule.convert(d("2.50")).toPlainString()).isEqualTo("70.00");    // an add-on
        assertThat(rule.convert(d("0.33")).toPlainString()).isEqualTo("9.00");     // 9.24 -> 9
        assertThat(rule.convert(d("0.34")).toPlainString()).isEqualTo("10.00");    // 9.52 -> 10
    }

    @Test
    void ownPrices_roundsHalfUp_andNeverRoundsTheRatioFirst() {
        // ratio 100 / 3 = 33.333...: 1.00 USD -> 33.33 -> 33; 1.50 -> 50.00 -> 50; 0.045 x 33.33 = 1.5 -> 2
        ZwgPrices.Rule rule = ZwgPrices.ownPrices().forCategory(category(VIP, "3.00", "100.00"));
        assertThat(rule.convert(d("1.00")).toPlainString()).isEqualTo("33.00");
        assertThat(rule.convert(d("1.50")).toPlainString()).isEqualTo("50.00");
        assertThat(rule.convert(d("0.045")).toPlainString()).isEqualTo("2.00");
    }

    @Test
    void aPaidAmountIsNeverBelowOneZig_andZeroStaysZero() {
        ZwgPrices.Rule own = ZwgPrices.ownPrices().forCategory(category(VIP, "100.00", "10.00"));
        assertThat(own.convert(d("0.01")).toPlainString()).isEqualTo("1.00");      // 0.001 -> 0 -> at least 1
        assertThat(own.convert(d("0.00")).toPlainString()).isEqualTo("0.00");      // an infant on a lap
        assertThat(own.convert(null)).isNull();
        ZwgPrices.Rule official = ZwgPrices.officialRate(d("0.5"), null).forCategory(category(VIP, "1", null));
        assertThat(official.convert(d("0.01")).toPlainString()).isEqualTo("1.00");
        assertThat(official.convert(BigDecimal.ZERO).toPlainString()).isEqualTo("0.00");
    }

    @Test
    void officialRate_isUsdTimesTheRate_roundedToWholeZig_withNoExactFullPrice() {
        ZwgPrices prices = ZwgPrices.officialRate(d("26.830000"), UUID.randomUUID());
        ZwgPrices.Rule rule = prices.forCategory(category(VIP, "10.00", "999.00"));
        assertThat(rule.convert(d("10.00")).toPlainString()).isEqualTo("268.00");  // 268.30
        assertThat(rule.convert(d("8.00")).toPlainString()).isEqualTo("215.00");   // 214.64
        assertThat(rule.convert(d("5.00")).toPlainString()).isEqualTo("134.00");   // 134.15
        assertThat(prices.mode()).isEqualTo(ZwgPrices.OFFICIAL_RATE);
        assertThat(prices.ratePerUsd()).isEqualByComparingTo("26.83");
    }

    @Test
    void officialRate_needsAPositiveRate() {
        assertThatThrownBy(() -> ZwgPrices.officialRate(BigDecimal.ZERO, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ZwgPrices.officialRate(null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ownPrices_offersOnlyATicketTypeWithAZwgPriceAndAUsdPrice() {
        ZwgPrices own = ZwgPrices.ownPrices();
        assertThat(own.offers(category(VIP, "10.00", "280.00"))).isTrue();
        assertThat(own.offers(category(VIP, "10.00", null))).isFalse();
        assertThat(own.offers(category(VIP, "0.00", "280.00"))).isFalse();
        assertThat(own.offers(null)).isFalse();
        assertThatThrownBy(() -> own.forCategory(category(VIP, "10.00", null)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ZwgPrices.officialRate(d("26.83"), null).offers(category(VIP, "10.00", null))).isTrue();
    }

    @Test
    void aBooking_isConvertedTicketByTicket_withItsDiscountsAddOnsAndTotals() {
        Map<UUID, CategoryLookupDTO> categories = Map.of(
                VIP, category(VIP, "10.00", "280.00"),   // ratio 28
                GA, category(GA, "4.00", "100.00"));     // ratio 25
        BookingAddOnDTO parking = BookingAddOnDTO.builder().addOnId(UUID.randomUUID()).name("Parking pass")
                .price(d("2.50")).build();
        List<ZwgPrices.Line> lines = List.of(
                // VIP at full price, a fixed promo of 1.00 off, one add-on
                new ZwgPrices.Line(VIP, d("10.00"), d("1.00"), List.of(parking)),
                // GA at full price, no discount, the same add-on at GA's ratio
                new ZwgPrices.Line(GA, d("4.00"), null, List.of(parking)),
                // an infant on a lap in GA
                new ZwgPrices.Line(GA, TicketFares.priceOf(new TicketFares.Fare("INFANT", "Infant", null, null, null),
                        null), null, List.of()));

        ZwgPrices.Converted c = ZwgPrices.ownPrices().convert(lines, categories);

        assertThat(c.paid()).extracting(BigDecimal::toPlainString).containsExactly("252.00", "100.00", "0.00");
        // VIP: conv(10.00) = 280.00 exactly, minus conv(9.00) = 252.00 -> 28.00 off
        assertThat(c.discounts().get(0).toPlainString()).isEqualTo("28.00");
        assertThat(c.discounts().get(1)).isNull();
        assertThat(c.discounts().get(2)).isNull();
        assertThat(c.addOns().get(0)).singleElement().satisfies(a -> {
            assertThat(a.getPrice().toPlainString()).isEqualTo("70.00");
            assertThat(a.getName()).isEqualTo("Parking pass");
            assertThat(a.getAddOnId()).isEqualTo(parking.getAddOnId());
        });
        assertThat(c.addOns().get(1).get(0).getPrice().toPlainString()).isEqualTo("63.00");   // 62.50 -> 63
        assertThat(c.addOns().get(2)).isEmpty();
        assertThat(c.addOnsTotal().toPlainString()).isEqualTo("133.00");
        assertThat(c.discountTotal().toPlainString()).isEqualTo("28.00");
        assertThat(c.total().toPlainString()).isEqualTo("485.00");                           // 252 + 100 + 0 + 133
        // The USD add-on the request carried is never changed in place.
        assertThat(parking.getPrice()).isEqualByComparingTo("2.50");
    }

    @Test
    void aBookingWithNoDiscountOrAddOns_hasNullTotalsForThem_likeAUsdBooking() {
        ZwgPrices.Converted c = ZwgPrices.officialRate(d("26.83"), null).convert(
                List.of(new ZwgPrices.Line(VIP, d("10.00"), null, List.of())),
                Map.of(VIP, category(VIP, "10.00", null)));
        assertThat(c.total().toPlainString()).isEqualTo("268.00");
        assertThat(c.discountTotal()).isNull();
        assertThat(c.addOnsTotal()).isNull();
    }
}
