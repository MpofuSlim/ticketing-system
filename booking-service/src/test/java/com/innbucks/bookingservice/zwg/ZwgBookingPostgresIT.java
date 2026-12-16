package com.innbucks.bookingservice.zwg;

import com.innbucks.bookingservice.controller.BookingController;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.testsupport.BookingStockPostgresTestBase;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Selling tickets in ZWG (TIC-180) through the real filter chain and Postgres:
 * own prices and the official rate end to end through the claim (totals, items,
 * add-ons, the promo code, the V50 currency columns and their CHECKs), a USD
 * booking unchanged but naming its currency, the views and the S2S read
 * carrying the currency, and the anonymous quote.
 */
@TestPropertySource(properties = "app.booking.zwg.enabled=true")
class ZwgBookingPostgresIT extends BookingStockPostgresTestBase {

    private static final UUID RATE_ID = UUID.fromString("5c2d9b7e-1f3a-4c8d-9e0f-1a2b3c4d5e6f");

    @MockitoBean
    private LoyaltyExchangeRateClient rates;

    private final UUID eventId = UUID.randomUUID();
    private final UUID vip = UUID.randomUUID();
    private final UUID general = UUID.randomUUID();
    private final UUID parking = UUID.randomUUID();
    private final UUID organizer = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        category(eventId, vip, "VIP", 20);
        category(eventId, general, "General", 20);
        CategoryLookupDTO vipType = CategoryLookupDTO.builder().seatCategoryId(vip).eventId(eventId).name("VIP")
                .price(new BigDecimal("10.00")).zwgPrice(new BigDecimal("280.00")).totalSeats(20)
                .addOns(List.of(CategoryLookupDTO.AddOn.builder().id(parking).name("Parking pass")
                        .price(new BigDecimal("2.50")).build()))
                .build();
        CategoryLookupDTO generalType = CategoryLookupDTO.builder().seatCategoryId(general).eventId(eventId)
                .name("General").price(new BigDecimal("4.00")).totalSeats(20).build();
        when(seatServiceClient.getCategory(vip)).thenReturn(ApiResult.ok(vipType));
        when(seatServiceClient.getCategory(general)).thenReturn(ApiResult.ok(generalType));
        when(seatServiceClient.categoriesForEvent(eventId)).thenReturn(ApiResult.ok(List.of(vipType, generalType)));
        when(eventServiceClient.getEventInternal(eq(eventId), any())).thenReturn(ApiResult.ok(
                EventLookupDTO.builder().eventId(eventId).tenantUserUuid(organizer).title("Harare Jazz").build()));
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Rate("ZWG",
                new BigDecimal("26.830000"), RATE_ID, Instant.parse("2026-12-01T06:00:00Z"), "ADMIN"));
        eventSells(ZwgPrices.OWN_PRICES);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM booking_items WHERE booking_id IN (SELECT id FROM bookings WHERE event_id = ?)",
                eventId);
        jdbc.update("DELETE FROM bookings WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM promo_codes WHERE event_id = ?", eventId);
        deleteSeeded();
    }

    private void eventSells(String zwgPricing) {
        when(eventServiceClient.salesWindow(eq(eventId), any())).thenReturn(ApiResult.ok("Sales window resolved",
                EventSalesWindowDTO.builder().eventId(eventId).status(EventSalesWindowDTO.ON_SALE)
                        .tenantUserUuid(organizer).zwgPricing(zwgPricing).build()));
    }

    private String buyer() {
        return bearer("buyer@example.com", List.of("CUSTOMER"), Map.of());
    }

    private ResultActions book(String currency, String promoCode, String seats) throws Exception {
        String extra = (currency == null ? "" : ",\"currency\":\"" + currency + "\"")
                + (promoCode == null ? "" : ",\"promoCode\":\"" + promoCode + "\"");
        return mvc.perform(post("/bookings").header("Authorization", buyer())
                .contentType(MediaType.APPLICATION_JSON).content("""
                {"eventId":"%s","customerName":"Rufaro Moyo","phoneNumber":"+263771234567"%s,"seats":%s}
                """.formatted(eventId, extra, seats)));
    }

    private Map<String, Object> row(UUID bookingId) {
        return jdbc.queryForMap("SELECT currency, zwg_pricing, fx_rate, fx_rate_id, total_amount, discount_amount, "
                + "add_ons_amount FROM bookings WHERE id = ?", bookingId);
    }

    @Test
    void ownPrices_endToEnd_throughTheClaim() throws Exception {
        jdbc.update("""
                INSERT INTO promo_codes (id, event_id, code, discount_type, discount_value, active, created_at)
                VALUES (?, ?, 'SAVE1', 'FIXED', 1.00, TRUE, now())""", UUID.randomUUID(), eventId);

        String created = book("zwg", "save1", """
                [{"categoryId":"%s","addOnIds":["%s"]},{"categoryId":"%s"}]""".formatted(vip, parking, vip))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.currency").value("ZWG"))
                .andExpect(jsonPath("$.data.totalAmount").value(574.00))   // 252 + 252 + 70
                .andExpect(jsonPath("$.data.discountAmount").value(56.00))
                .andExpect(jsonPath("$.data.addOnsAmount").value(70.00))
                .andExpect(jsonPath("$.data.items[0].priceAtBooking").value(252.00))
                .andExpect(jsonPath("$.data.items[0].addOns[0].price").value(70.00))
                .andExpect(jsonPath("$.data.items[1].priceAtBooking").value(252.00))
                .andReturn().getResponse().getContentAsString();
        UUID bookingId = UUID.fromString(JsonPath.read(created, "$.data.id"));
        String viewToken = JsonPath.read(created, "$.data.viewToken");

        Map<String, Object> row = row(bookingId);
        assertThat(row.get("currency")).isEqualTo("ZWG");
        assertThat(row.get("zwg_pricing")).isEqualTo("OWN_PRICES");
        assertThat(row.get("fx_rate")).isNull();
        assertThat(row.get("fx_rate_id")).isNull();
        assertThat((BigDecimal) row.get("total_amount")).isEqualByComparingTo("574.00");
        assertThat(jdbc.queryForList("SELECT price_at_booking FROM booking_items WHERE booking_id = ? "
                + "ORDER BY seat_number", BigDecimal.class, bookingId))
                .extracting(BigDecimal::toPlainString).containsExactly("252.00", "252.00");
        assertThat(jdbc.queryForObject("SELECT add_ons FROM booking_items WHERE booking_id = ? AND seat_number = 1",
                String.class, bookingId)).contains("70.00").doesNotContain("2.50");
        // Stock is claimed exactly as for a USD booking.
        assertThat(remaining(vip)).isEqualTo(18);

        // The buyer's public view, and the S2S read payment-service prices the payment from.
        mvc.perform(get("/bookings/view/" + viewToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currency").value("ZWG"))
                .andExpect(jsonPath("$.data.totalAmount").value(574.00));
        mvc.perform(get("/bookings/internal/" + bookingId).header("X-Internal-Token", internalToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currency").value("ZWG"))
                .andExpect(jsonPath("$.data.totalAmount").value(574.00));
    }

    @Test
    void officialRate_endToEnd_storesTheRateUsed() throws Exception {
        eventSells(ZwgPrices.OFFICIAL_RATE);

        String created = book("ZWG", null, """
                [{"categoryId":"%s"},{"categoryId":"%s"}]""".formatted(vip, general))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.currency").value("ZWG"))
                .andExpect(jsonPath("$.data.items[0].priceAtBooking").value(268.00))
                .andExpect(jsonPath("$.data.items[1].priceAtBooking").value(107.00))
                .andExpect(jsonPath("$.data.totalAmount").value(375.00))
                .andReturn().getResponse().getContentAsString();
        UUID bookingId = UUID.fromString(JsonPath.read(created, "$.data.id"));

        Map<String, Object> row = row(bookingId);
        assertThat(row.get("currency")).isEqualTo("ZWG");
        assertThat(row.get("zwg_pricing")).isEqualTo("OFFICIAL_RATE");
        assertThat((BigDecimal) row.get("fx_rate")).isEqualByComparingTo("26.83");
        assertThat(row.get("fx_rate_id")).isEqualTo(RATE_ID);
        assertThat(row.get("discount_amount")).isNull();
        assertThat(row.get("add_ons_amount")).isNull();
    }

    @Test
    void aUsdBooking_isUnchanged_butNamesItsCurrency() throws Exception {
        String created = book(null, null, """
                [{"categoryId":"%s","addOnIds":["%s"]},{"categoryId":"%s"}]""".formatted(vip, parking, general))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.currency").value("USD"))
                .andExpect(jsonPath("$.data.totalAmount").value(16.50))
                .andExpect(jsonPath("$.data.items[0].priceAtBooking").value(10.00))
                .andExpect(jsonPath("$.data.items[0].addOns[0].price").value(2.50))
                .andReturn().getResponse().getContentAsString();
        UUID bookingId = UUID.fromString(JsonPath.read(created, "$.data.id"));

        Map<String, Object> row = row(bookingId);
        assertThat(row.get("currency")).isEqualTo("USD");
        assertThat(row.get("zwg_pricing")).isNull();
        assertThat(row.get("fx_rate")).isNull();
    }

    @Test
    void refusals_holdNothing() throws Exception {
        book("ZWG", null, "[{\"categoryId\":\"%s\"}]".formatted(general))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        "\"General\" isn't sold in ZWG. Pay in USD or choose another ticket type."))
                .andExpect(jsonPath("$.data.errorCode").value("CURRENCY_NOT_OFFERED"))
                .andExpect(jsonPath("$.data.categoryId").value(general.toString()));

        eventSells(null);
        book("ZWG", null, "[{\"categoryId\":\"%s\"}]".formatted(vip))
                .andExpect(status().isConflict())
                .andExpect(content().json(BookingController.EXAMPLE_CURRENCY_NOT_OFFERED, JsonCompareMode.STRICT));

        eventSells(ZwgPrices.OFFICIAL_RATE);
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.NoRate("ZWG"));
        book("ZWG", null, "[{\"categoryId\":\"%s\"}]".formatted(vip))
                .andExpect(status().isConflict())
                .andExpect(content().json(BookingController.EXAMPLE_NO_ZWG_RATE, JsonCompareMode.STRICT));
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Unavailable("503"));
        book("ZWG", null, "[{\"categoryId\":\"%s\"}]".formatted(vip))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().json(BookingController.EXAMPLE_ZWG_RATE_UNCHECKED, JsonCompareMode.STRICT));

        book("ZAR", null, "[{\"categoryId\":\"%s\"}]".formatted(vip))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.currency").value("Must be USD or ZWG."));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE event_id = ?", Integer.class, eventId))
                .isZero();
        assertThat(remaining(vip)).isEqualTo(20);
        assertThat(remaining(general)).isEqualTo(20);
    }

    @Test
    void theDatabaseRefusesAZwgBookingWithoutItsPricing_andARateWithoutOfficialPricing() {
        String insert = """
                INSERT INTO bookings (id, version, event_id, confirmation_number, link_token, status, total_amount,
                                      currency, zwg_pricing, fx_rate, availability_released, created_at)
                VALUES (?, 0, ?, ?, ?, 'PENDING', 1.00, ?, ?, ?, FALSE, now())""";
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), eventId,
                        "INN-IT-" + UUID.randomUUID().toString().substring(0, 8), UUID.randomUUID().toString()
                                .replace("-", ""), "ZWG", null, null))
                .hasMessageContaining("chk_bookings_zwg_pricing");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), eventId,
                        "INN-IT-" + UUID.randomUUID().toString().substring(0, 8), UUID.randomUUID().toString()
                                .replace("-", ""), "ZWG", "OWN_PRICES", new BigDecimal("26.83")))
                .hasMessageContaining("chk_bookings_fx_rate");
    }

    @Test
    void theQuote_isPublic_andCachedAMinute() throws Exception {
        eventSells(ZwgPrices.OFFICIAL_RATE);
        mvc.perform(get("/bookings/currencies/" + eventId))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.data.currencies[1]").value("ZWG"))
                .andExpect(jsonPath("$.data.rate.ratePerUsd").value(26.83))
                .andExpect(jsonPath("$.data.categories[0].zwg.price").value(268.00));
    }
}
