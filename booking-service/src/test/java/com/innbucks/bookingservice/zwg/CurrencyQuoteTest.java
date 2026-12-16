package com.innbucks.bookingservice.zwg;

import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.controller.CurrencyQuoteController;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.exception.GlobalExceptionHandler;
import com.innbucks.bookingservice.exception.SeatServiceUnavailableException;
import com.innbucks.bookingservice.service.BookingService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The public currency quote ({@code GET /bookings/currencies/{eventId}},
 * TIC-180) through standalone MockMvc and the real exception handler: the
 * same converter a booking uses, ZWG left out (never an error) when it is not
 * offered, and the booking's own 404 / 503 for the event.
 */
class CurrencyQuoteTest {

    private static final UUID EVENT = UUID.fromString("3fa85f64-5717-4562-b3fc-2c963f66afa6");
    private static final UUID VIP = UUID.fromString("8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11");
    private static final UUID GA = UUID.randomUUID();
    private static final UUID PARKING = UUID.fromString("a1b2c3d4-0e1f-4a2b-8c3d-4e5f6a7b8c01");

    private final BookingService bookings = mock(BookingService.class);
    private final SeatServiceClient seats = mock(SeatServiceClient.class);
    private final LoyaltyExchangeRateClient rates = mock(LoyaltyExchangeRateClient.class);

    private MockMvc mvc(boolean enabled) {
        ZwgProperties props = new ZwgProperties();
        props.setEnabled(enabled);
        CurrencyQuoteService service = new CurrencyQuoteService(bookings, seats,
                new ZwgCheckout(props, rates, "USD"));
        return MockMvcBuilders.standaloneSetup(new CurrencyQuoteController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private void event(String status, String zwgPricing) {
        when(bookings.liveSalesWindow(EVENT)).thenReturn(EventSalesWindowDTO.builder().eventId(EVENT)
                .status(status).zwgPricing(zwgPricing).build());
    }

    private void ticketTypes() {
        when(seats.categoriesForEvent(EVENT)).thenReturn(ApiResult.ok("ok", List.of(
                CategoryLookupDTO.builder().seatCategoryId(VIP).eventId(EVENT).name("VIP")
                        .price(new BigDecimal("10.00")).currentPrice(new BigDecimal("8.00"))
                        .zwgPrice(new BigDecimal("280.00"))
                        .addOns(List.of(CategoryLookupDTO.AddOn.builder().id(PARKING).name("Parking pass")
                                .price(new BigDecimal("5.00")).build()))
                        .fares(List.of(
                                CategoryLookupDTO.Fare.builder().fareType("child").name("Child")
                                        .priceMode("PERCENT").percent(50).build(),
                                CategoryLookupDTO.Fare.builder().fareType("INFANT").name("Infant on a lap").build()))
                        .build(),
                CategoryLookupDTO.builder().seatCategoryId(GA).eventId(EVENT).name("General")
                        .price(new BigDecimal("4.00")).build())));
    }

    @Test
    void officialRate_everyAmountInBothCurrencies_publicAndCachedAMinute() throws Exception {
        event(EventSalesWindowDTO.ON_SALE, ZwgPrices.OFFICIAL_RATE);
        ticketTypes();
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Rate("ZWG",
                new BigDecimal("26.830000"), UUID.randomUUID(), Instant.parse("2026-12-01T06:00:00Z"), "ADMIN"));

        mvc(true).perform(get("/bookings/currencies/" + EVENT))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.message").value("Prices resolved"))
                .andExpect(jsonPath("$.data.eventId").value(EVENT.toString()))
                .andExpect(jsonPath("$.data.currencies[0]").value("USD"))
                .andExpect(jsonPath("$.data.currencies[1]").value("ZWG"))
                .andExpect(jsonPath("$.data.zwgPricing").value("OFFICIAL_RATE"))
                .andExpect(jsonPath("$.data.rate.ratePerUsd").value(26.83))
                .andExpect(jsonPath("$.data.categories[0].usd.price").value(10.00))
                .andExpect(jsonPath("$.data.categories[0].usd.currentPrice").value(8.00))
                .andExpect(jsonPath("$.data.categories[0].zwg.price").value(268.00))
                .andExpect(jsonPath("$.data.categories[0].zwg.currentPrice").value(215.00))
                .andExpect(jsonPath("$.data.categories[0].addOns[0].usd").value(5.00))
                .andExpect(jsonPath("$.data.categories[0].addOns[0].zwg").value(134.00))
                .andExpect(jsonPath("$.data.categories[0].fares[0].fareType").value("CHILD"))
                .andExpect(jsonPath("$.data.categories[0].fares[0].usd").value(4.00))
                .andExpect(jsonPath("$.data.categories[0].fares[0].zwg").value(107.00))
                .andExpect(jsonPath("$.data.categories[0].fares[1].usd").value(0.00))
                .andExpect(jsonPath("$.data.categories[0].fares[1].zwg").value(0.00))
                // At the official rate every ticket type is sold in ZWG.
                .andExpect(jsonPath("$.data.categories[1].zwg.price").value(107.00))
                .andExpect(jsonPath("$.data.categories[1].usd.currentPrice").value(4.00));
    }

    @Test
    void ownPrices_aTicketTypeWithNoZwgPrice_hasNoZwg_andTheFullPriceIsExact() throws Exception {
        event(EventSalesWindowDTO.NOT_YET_ON_SALE, ZwgPrices.OWN_PRICES);
        ticketTypes();

        mvc(true).perform(get("/bookings/currencies/" + EVENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.zwgPricing").value("OWN_PRICES"))
                .andExpect(jsonPath("$.data.rate").isEmpty())
                .andExpect(jsonPath("$.data.categories[0].zwg.price").value(280.00))
                .andExpect(jsonPath("$.data.categories[0].zwg.currentPrice").value(224.00))
                .andExpect(jsonPath("$.data.categories[0].addOns[0].zwg").value(140.00))
                .andExpect(jsonPath("$.data.categories[1].zwg").isEmpty());
    }

    @Test
    void zwgIsLeftOut_neverAnError_whenTheSwitchIsOff_theEventIsUsdOnly_orThereIsNoRate() throws Exception {
        ticketTypes();
        event(EventSalesWindowDTO.ON_SALE, ZwgPrices.OWN_PRICES);
        mvc(false).perform(get("/bookings/currencies/" + EVENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currencies.length()").value(1))
                .andExpect(jsonPath("$.data.zwgPricing").isEmpty())
                .andExpect(jsonPath("$.data.categories[0].zwg").isEmpty())
                .andExpect(jsonPath("$.data.categories[0].addOns[0].zwg").isEmpty());

        event(EventSalesWindowDTO.ON_SALE, null);
        mvc(true).perform(get("/bookings/currencies/" + EVENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currencies.length()").value(1));

        event(EventSalesWindowDTO.ON_SALE, ZwgPrices.OFFICIAL_RATE);
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.NoRate("ZWG"));
        mvc(true).perform(get("/bookings/currencies/" + EVENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currencies.length()").value(1))
                .andExpect(jsonPath("$.data.rate").isEmpty());

        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Unavailable("503"));
        mvc(true).perform(get("/bookings/currencies/" + EVENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currencies.length()").value(1));
    }

    @Test
    void anUnpublishedOrUnknownEvent_isTheBookingsOwn404() throws Exception {
        for (String hidden : List.of(EventSalesWindowDTO.NOT_PUBLISHED, EventSalesWindowDTO.NOT_FOUND)) {
            event(hidden, ZwgPrices.OWN_PRICES);
            mvc(true).perform(get("/bookings/currencies/" + EVENT))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.message").value("Event not found"))
                    .andExpect(jsonPath("$.data.errorCode").value("EVENT_NOT_FOUND"));
        }
    }

    @Test
    void eventServiceOrSeatServiceNotAnswering_isA503() throws Exception {
        when(bookings.liveSalesWindow(EVENT)).thenReturn(null);
        mvc(true).perform(get("/bookings/currencies/" + EVENT))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("We couldn't check this event just now. Please try again."))
                .andExpect(jsonPath("$.data.errorCode").value("TRY_AGAIN"));

        event(EventSalesWindowDTO.ON_SALE, null);
        when(seats.categoriesForEvent(eq(EVENT))).thenThrow(new SeatServiceUnavailableException("down"));
        mvc(true).perform(get("/bookings/currencies/" + EVENT))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(
                        "We're having trouble checking seat availability right now. Please try again in a moment."));
        when(rates.rateFor(any())).thenReturn(null);
    }
}
