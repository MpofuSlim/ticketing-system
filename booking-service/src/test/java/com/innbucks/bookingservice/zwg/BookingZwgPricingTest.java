package com.innbucks.bookingservice.zwg;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.BookingResponseDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.CreateBookingRequestDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.entity.PromoCode;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.repository.BookingItemRepository;
import com.innbucks.bookingservice.repository.BookingRepository;
import com.innbucks.bookingservice.repository.CategoryInventoryRepository;
import com.innbucks.bookingservice.repository.PromoCodeRepository;
import com.innbucks.bookingservice.service.BookingService;
import com.innbucks.bookingservice.service.QrCodeGenerator;
import com.innbucks.bookingservice.testsupport.OnSaleEvents;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@code POST /bookings} in ZWG (TIC-180): the switch, each refusal (before
 * anything is held), and what a ZWG booking stores. A USD booking is
 * unchanged, and now names its currency.
 */
class BookingZwgPricingTest {

    private static final UUID VIP = UUID.randomUUID();
    private static final UUID GA = UUID.randomUUID();
    private static final UUID PARKING = UUID.randomUUID();
    private static final UUID RATE_ID = UUID.randomUUID();
    private static final String PHONE = "+263771234567";

    private final UUID eventId = UUID.randomUUID();
    private final BookingRepository bookingRepo = mock(BookingRepository.class);
    private final BookingItemRepository itemRepo = mock(BookingItemRepository.class);
    private final CategoryInventoryRepository inventory = mock(CategoryInventoryRepository.class);
    private final SeatServiceClient seats = mock(SeatServiceClient.class);
    private final EventServiceClient events = mock(EventServiceClient.class);
    private final LoyaltyExchangeRateClient rates = mock(LoyaltyExchangeRateClient.class);

    BookingZwgPricingTest() {
        when(inventory.seedIfAbsent(any(), anyInt())).thenReturn(1);
        when(inventory.tryClaim(any(), anyInt())).thenReturn(1);
        when(seats.getCategory(VIP)).thenReturn(ApiResult.ok("ok", CategoryLookupDTO.builder()
                .seatCategoryId(VIP).eventId(eventId).name("VIP").price(new BigDecimal("10.00"))
                .zwgPrice(new BigDecimal("280.00")).totalSeats(100)
                .addOns(List.of(CategoryLookupDTO.AddOn.builder().id(PARKING).name("Parking pass")
                        .price(new BigDecimal("2.50")).build()))
                .fares(List.of(CategoryLookupDTO.Fare.builder().fareType("INFANT").name("Infant on a lap").build(),
                        CategoryLookupDTO.Fare.builder().fareType("CHILD").name("Child").priceMode("PERCENT")
                                .percent(50).build()))
                .build()));
        when(seats.getCategory(GA)).thenReturn(ApiResult.ok("ok", CategoryLookupDTO.builder()
                .seatCategoryId(GA).eventId(eventId).name("General").price(new BigDecimal("4.00"))
                .totalSeats(100).build()));
    }

    private void eventSells(String zwgPricing) {
        when(events.salesWindow(any(), any())).thenReturn(ApiResult.ok("Sales window resolved",
                EventSalesWindowDTO.builder().eventId(eventId).status(EventSalesWindowDTO.ON_SALE)
                        .zwgPricing(zwgPricing).build()));
    }

    private ZwgCheckout checkout(boolean enabled) {
        ZwgProperties props = new ZwgProperties();
        props.setEnabled(enabled);
        return new ZwgCheckout(props, rates, "USD");
    }

    private BookingService service(ZwgCheckout checkout) {
        BookingService service = new BookingService(bookingRepo, itemRepo, inventory, seats,
                mock(ApplicationEventPublisher.class), new QrCodeGenerator(), OnSaleEvents.providerFor(events),
                mock(PlatformTransactionManager.class));
        if (checkout != null) {
            service.setZwgCheckout(checkout);
        }
        return service;
    }

    private CreateBookingRequestDTO request(String currency, UUID... categories) {
        CreateBookingRequestDTO r = new CreateBookingRequestDTO();
        r.setEventId(eventId);
        r.setCustomerName("Rufaro Moyo");
        r.setCurrency(currency);
        List<CreateBookingRequestDTO.SeatItemRequest> seatList = new ArrayList<>();
        for (UUID c : categories) {
            CreateBookingRequestDTO.SeatItemRequest seat = new CreateBookingRequestDTO.SeatItemRequest();
            seat.setCategoryId(c);
            seatList.add(seat);
        }
        r.setSeats(seatList);
        return r;
    }

    private Booking savedBooking() {
        ArgumentCaptor<Booking> booking = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepo, atLeastOnce()).save(booking.capture());
        return booking.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<BookingItem> savedItems() {
        ArgumentCaptor<List<BookingItem>> items = ArgumentCaptor.forClass(List.class);
        verify(itemRepo).saveAllAndFlush(items.capture());
        return items.getValue();
    }

    private static void assertRefused(ApiProblemException ex, HttpStatus status, String code, String message) {
        assertThat(ex.getStatus()).isEqualTo(status);
        assertThat(ex.getErrorCode()).isEqualTo(code);
        assertThat(ex.getMessage()).isEqualTo(message);
    }

    // ---- the switch -----------------------------------------------------------

    @Test
    void switchedOff_aZwgBookingIsRefusedBeforeAnythingIsReadOrHeld() {
        eventSells(ZwgPrices.OWN_PRICES);
        for (BookingService service : List.of(service(null), service(checkout(false)))) {
            ApiProblemException ex = org.junit.jupiter.api.Assertions.assertThrows(
                    ApiProblemException.class, () -> service.createBooking(null, PHONE, request("zwg", VIP)));
            assertRefused(ex, HttpStatus.CONFLICT, "CURRENCY_NOT_OFFERED", "This event sells in USD only.");
        }
        verifyNoInteractions(events, seats, rates, inventory);
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void aUsdBooking_isUnchanged_andNamesItsCurrency_whateverTheSwitch() {
        eventSells(ZwgPrices.OFFICIAL_RATE);
        BookingResponseDTO created = service(checkout(true)).createBooking(null, PHONE, request(null, VIP, GA));

        Booking saved = savedBooking();
        assertThat(saved.getCurrency()).isEqualTo("USD");
        assertThat(saved.getZwgPricing()).isNull();
        assertThat(saved.getFxRate()).isNull();
        assertThat(saved.getFxRateId()).isNull();
        assertThat(saved.getTotalAmount()).isEqualByComparingTo("14.00");
        assertThat(savedItems()).extracting(i -> i.getPriceAtBooking().toPlainString())
                .containsExactly("10.00", "4.00");
        assertThat(created.getCurrency()).isEqualTo("USD");
        verifyNoInteractions(rates);
    }

    @Test
    void usdInAnyCase_isTheCellCurrency() {
        eventSells(null);
        BookingResponseDTO created = service(null).createBooking(null, PHONE, request(" usd ", GA));
        assertThat(created.getCurrency()).isEqualTo("USD");
        assertThat(savedBooking().getCurrency()).isEqualTo("USD");
    }

    // ---- refusals --------------------------------------------------------------

    @Test
    void anEventThatSellsInUsdOnly_refusesZwg_beforeTheTicketTypesAreRead() {
        eventSells(null);
        ApiProblemException ex = org.junit.jupiter.api.Assertions.assertThrows(ApiProblemException.class,
                () -> service(checkout(true)).createBooking(null, PHONE, request("ZWG", VIP)));
        assertRefused(ex, HttpStatus.CONFLICT, "CURRENCY_NOT_OFFERED", "This event sells in USD only.");
        verifyNoInteractions(seats, rates, inventory);
    }

    @Test
    void ownPrices_aTicketTypeWithNoZwgPrice_isRefusedAndNamed() {
        eventSells(ZwgPrices.OWN_PRICES);
        ApiProblemException ex = org.junit.jupiter.api.Assertions.assertThrows(ApiProblemException.class,
                () -> service(checkout(true)).createBooking(null, PHONE, request("ZWG", VIP, GA)));
        assertRefused(ex, HttpStatus.CONFLICT, "CURRENCY_NOT_OFFERED",
                "\"General\" isn't sold in ZWG. Pay in USD or choose another ticket type.");
        assertThat(ex.data()).containsEntry("categoryId", GA);
        verifyNoInteractions(inventory);
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void officialRate_noRateInForce_isRefused_andNoAnswerIsATryAgain() {
        eventSells(ZwgPrices.OFFICIAL_RATE);
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.NoRate("ZWG"));
        ApiProblemException noRate = org.junit.jupiter.api.Assertions.assertThrows(ApiProblemException.class,
                () -> service(checkout(true)).createBooking(null, PHONE, request("ZWG", GA)));
        assertRefused(noRate, HttpStatus.CONFLICT, "CURRENCY_NOT_OFFERED",
                "ZWG isn't available for this event right now. Please pay in USD.");

        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Unavailable("503"));
        ApiProblemException unchecked = org.junit.jupiter.api.Assertions.assertThrows(ApiProblemException.class,
                () -> service(checkout(true)).createBooking(null, PHONE, request("ZWG", GA)));
        assertRefused(unchecked, HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN",
                "We couldn't check the ZWG rate just now. Please try again.");
        verifyNoInteractions(inventory);
        verify(bookingRepo, never()).save(any());
    }

    @Test
    void anUnknownSettingFromANewerEventService_failsClosed() {
        eventSells("SOMETHING_NEW");
        ApiProblemException ex = org.junit.jupiter.api.Assertions.assertThrows(ApiProblemException.class,
                () -> service(checkout(true)).createBooking(null, PHONE, request("ZWG", GA)));
        assertRefused(ex, HttpStatus.CONFLICT, "CURRENCY_NOT_OFFERED", "This event sells in USD only.");
    }

    // ---- what a ZWG booking stores ------------------------------------------------

    @Test
    void ownPrices_storesZwgAmounts_withTheRatioAppliedToFaresAddOnsAndThePromoCode() {
        eventSells(ZwgPrices.OWN_PRICES);
        PromoCodeRepository promos = mock(PromoCodeRepository.class);
        when(promos.lockByEventIdAndCode(eventId, "SAVE1")).thenReturn(Optional.of(PromoCode.builder()
                .id(UUID.randomUUID()).code("SAVE1").discountType(PromoCode.DiscountType.FIXED)
                .discountValue(new BigDecimal("1.00")).active(true).build()));
        BookingService service = service(checkout(true));
        service.setPromoCodeRepository(promos);

        CreateBookingRequestDTO r = request("zwg", VIP, VIP, VIP);
        r.setPromoCode("save1");
        r.getSeats().get(0).setAddOnIds(List.of(PARKING));
        r.getSeats().get(1).setFareType("CHILD");
        r.getSeats().get(2).setFareType("INFANT");
        BookingResponseDTO created = service.createBooking(null, PHONE, r);

        List<BookingItem> items = savedItems();
        // Adult: USD 10.00 - 1.00 = 9.00 -> 252 ZiG, 28 off (280 exactly at the full price).
        assertThat(items.get(0).getPriceAtBooking().toPlainString()).isEqualTo("252.00");
        assertThat(items.get(0).getDiscountAmount().toPlainString()).isEqualTo("28.00");
        assertThat(items.get(0).getAddOns()).singleElement()
                .satisfies(a -> assertThat(a.getPrice().toPlainString()).isEqualTo("70.00"));
        // Child at 50%: USD 5.00 - 1.00 = 4.00 -> 112 ZiG; 5.00 -> 140, so 28 off.
        assertThat(items.get(1).getPriceAtBooking().toPlainString()).isEqualTo("112.00");
        assertThat(items.get(1).getDiscountAmount().toPlainString()).isEqualTo("28.00");
        // An infant on a lap pays nothing, and gets no promo.
        assertThat(items.get(2).getPriceAtBooking().toPlainString()).isEqualTo("0.00");
        assertThat(items.get(2).getDiscountAmount()).isNull();

        Booking saved = savedBooking();
        assertThat(saved.getCurrency()).isEqualTo("ZWG");
        assertThat(saved.getZwgPricing()).isEqualTo("OWN_PRICES");
        assertThat(saved.getFxRate()).isNull();
        assertThat(saved.getFxRateId()).isNull();
        assertThat(saved.getDiscountAmount().toPlainString()).isEqualTo("56.00");
        assertThat(saved.getAddOnsAmount().toPlainString()).isEqualTo("70.00");
        assertThat(saved.getTotalAmount().toPlainString()).isEqualTo("434.00");     // 252 + 112 + 0 + 70
        assertThat(created.getCurrency()).isEqualTo("ZWG");
        assertThat(created.getTotalAmount()).isEqualByComparingTo("434.00");
        verifyNoInteractions(rates);
    }

    @Test
    void officialRate_storesUsdTimesTheRate_andTheRateUsed() {
        eventSells(ZwgPrices.OFFICIAL_RATE);
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Rate("ZWG",
                new BigDecimal("26.830000"), RATE_ID, Instant.parse("2026-12-01T06:00:00Z"), "ADMIN"));

        BookingResponseDTO created = service(checkout(true)).createBooking(null, PHONE, request("ZWG", VIP, GA));

        assertThat(savedItems()).extracting(i -> i.getPriceAtBooking().toPlainString())
                .containsExactly("268.00", "107.00");                                 // 268.30, 107.32
        Booking saved = savedBooking();
        assertThat(saved.getCurrency()).isEqualTo("ZWG");
        assertThat(saved.getZwgPricing()).isEqualTo("OFFICIAL_RATE");
        assertThat(saved.getFxRate()).isEqualByComparingTo("26.83");
        assertThat(saved.getFxRateId()).isEqualTo(RATE_ID);
        assertThat(saved.getTotalAmount().toPlainString()).isEqualTo("375.00");
        assertThat(saved.getDiscountAmount()).isNull();
        assertThat(saved.getAddOnsAmount()).isNull();
        assertThat(created.getCurrency()).isEqualTo("ZWG");
    }

    @Test
    void theCurrencyFallsBackToTheCellsOnABookingMadeBeforeV50() {
        Booking old = Booking.builder().build();
        assertThat(old.currencyOr("usd")).isEqualTo("USD");
        assertThat(old.currencyOr(null)).isEqualTo("USD");
        assertThat(Booking.builder().currency("ZWG").build().currencyOr("USD")).isEqualTo("ZWG");
    }

    @Test
    void theRequestFieldAcceptsUsdOrZwgInAnyCase_andNothingElse() {
        jakarta.validation.Validator validator = jakarta.validation.Validation.buildDefaultValidatorFactory()
                .getValidator();
        for (String ok : new String[]{null, "USD", "zwg", " Zwg "}) {
            CreateBookingRequestDTO r = request(ok, GA);
            assertThat(validator.validateProperty(r, "currency")).as(String.valueOf(ok)).isEmpty();
        }
        for (String bad : new String[]{"", "ZAR", "US", "ZWL", "ZWGX"}) {
            CreateBookingRequestDTO r = request(bad, GA);
            assertThat(validator.validateProperty(r, "currency")).as(bad).singleElement()
                    .satisfies(v -> assertThat(v.getMessage()).isEqualTo("Must be USD or ZWG."));
        }
        assertThatThrownBy(() -> { throw ZwgCheckout.usdOnly(); }).isInstanceOf(ApiProblemException.class);
    }

    @Test
    void theSwaggerExamples_carryTheMessagesTheServiceThrows() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        var usdOnly = json.readTree(com.innbucks.bookingservice.controller.BookingController.EXAMPLE_CURRENCY_NOT_OFFERED);
        assertThat(usdOnly.get("message").asText()).isEqualTo(ZwgCheckout.USD_ONLY_MESSAGE);
        assertThat(usdOnly.at("/data/errorCode").asText()).isEqualTo(ZwgCheckout.CURRENCY_NOT_OFFERED);
        var noRate = json.readTree(com.innbucks.bookingservice.controller.BookingController.EXAMPLE_NO_ZWG_RATE);
        assertThat(noRate.get("message").asText()).isEqualTo(ZwgCheckout.NO_RATE_MESSAGE);
        var unchecked = json.readTree(
                com.innbucks.bookingservice.controller.BookingController.EXAMPLE_ZWG_RATE_UNCHECKED);
        assertThat(unchecked.get("message").asText()).isEqualTo(ZwgCheckout.RATE_UNCHECKED_MESSAGE);
        assertThat(unchecked.at("/data/errorCode").asText()).isEqualTo("TRY_AGAIN");
        var type = json.readTree(com.innbucks.bookingservice.controller.BookingController.EXAMPLE_TICKET_TYPE_NOT_IN_ZWG);
        assertThat(type.get("message").asText())
                .isEqualTo("\"General\" isn't sold in ZWG. Pay in USD or choose another ticket type.");
    }
}
