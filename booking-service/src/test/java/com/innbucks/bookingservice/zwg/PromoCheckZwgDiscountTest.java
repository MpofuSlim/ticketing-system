package com.innbucks.bookingservice.zwg;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.CreateBookingRequestDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.dto.promo.PromoCodeCheckDTO;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.entity.PromoCode;
import com.innbucks.bookingservice.repository.BookingItemRepository;
import com.innbucks.bookingservice.repository.BookingRepository;
import com.innbucks.bookingservice.repository.CategoryInventoryRepository;
import com.innbucks.bookingservice.repository.PromoCodeRepository;
import com.innbucks.bookingservice.service.BookingService;
import com.innbucks.bookingservice.service.PromoCodeZwgDiscounts;
import com.innbucks.bookingservice.service.QrCodeGenerator;
import com.innbucks.bookingservice.testsupport.OnSaleEvents;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TIC-181: the public promo check's ZiG figure for a FIXED code is exactly what
 * {@code POST /bookings} takes off one ticket of that type in a ZWG booking, at
 * own prices and at the official rate. PERCENT codes, USD-only events and an
 * unreadable rate carry no figure, and never fail the check.
 */
class PromoCheckZwgDiscountTest {

    private static final UUID VIP = UUID.randomUUID();
    private static final UUID GA = UUID.randomUUID();
    private static final UUID RATE_ID = UUID.randomUUID();
    private static final String PHONE = "+263771234567";
    private static final BigDecimal USD_OFF = new BigDecimal("0.55");

    private final UUID eventId = UUID.randomUUID();
    private final BookingRepository bookingRepo = mock(BookingRepository.class);
    private final BookingItemRepository itemRepo = mock(BookingItemRepository.class);
    private final CategoryInventoryRepository inventory = mock(CategoryInventoryRepository.class);
    private final SeatServiceClient seats = mock(SeatServiceClient.class);
    private final EventServiceClient events = mock(EventServiceClient.class);
    private final LoyaltyExchangeRateClient rates = mock(LoyaltyExchangeRateClient.class);

    private final CategoryLookupDTO vip = CategoryLookupDTO.builder()
            .seatCategoryId(VIP).eventId(eventId).name("VIP").price(new BigDecimal("10.00"))
            .currentPrice(new BigDecimal("10.00")).zwgPrice(new BigDecimal("283.00")).totalSeats(100).build();
    private final CategoryLookupDTO ga = CategoryLookupDTO.builder()
            .seatCategoryId(GA).eventId(eventId).name("General").price(new BigDecimal("4.00"))
            .currentPrice(new BigDecimal("4.00")).totalSeats(100).build();

    PromoCheckZwgDiscountTest() {
        when(inventory.seedIfAbsent(any(), anyInt())).thenReturn(1);
        when(inventory.tryClaim(any(), anyInt())).thenReturn(1);
        when(seats.getCategory(VIP)).thenReturn(ApiResult.ok("ok", vip));
        when(seats.getCategory(GA)).thenReturn(ApiResult.ok("ok", ga));
        when(seats.categoriesForEvent(eventId)).thenReturn(ApiResult.ok("ok", List.of(vip, ga)));
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Rate("ZWG",
                new BigDecimal("26.830000"), RATE_ID, Instant.parse("2026-12-01T06:00:00Z"), "ADMIN"));
    }

    private void eventSells(String zwgPricing) {
        when(events.salesWindow(any(), any())).thenReturn(ApiResult.ok("Sales window resolved",
                EventSalesWindowDTO.builder().eventId(eventId).status(EventSalesWindowDTO.ON_SALE)
                        .zwgPricing(zwgPricing).build()));
    }

    private ZwgCheckout checkout() {
        ZwgProperties props = new ZwgProperties();
        props.setEnabled(true);
        return new ZwgCheckout(props, rates, "USD");
    }

    private BookingService bookingService() {
        BookingService service = new BookingService(bookingRepo, itemRepo, inventory, seats,
                mock(ApplicationEventPublisher.class), new QrCodeGenerator(), OnSaleEvents.providerFor(events),
                mock(PlatformTransactionManager.class));
        service.setZwgCheckout(checkout());
        PromoCodeRepository promos = mock(PromoCodeRepository.class);
        when(promos.lockByEventIdAndCode(eventId, "SAVE")).thenReturn(Optional.of(PromoCode.builder()
                .id(UUID.randomUUID()).code("SAVE").discountType(PromoCode.DiscountType.FIXED)
                .discountValue(USD_OFF).active(true).build()));
        service.setPromoCodeRepository(promos);
        return service;
    }

    @SuppressWarnings("unchecked")
    private PromoCodeZwgDiscounts discounts(BookingService service) {
        ObjectProvider<ZwgCheckout> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(checkout());
        return new PromoCodeZwgDiscounts(service, seats, provider);
    }

    private static PromoCodeCheckDTO checked(String type, String value, List<UUID> categories) {
        return PromoCodeCheckDTO.builder().code("SAVE").discountType(type).discountValue(new BigDecimal(value))
                .categoryIds(categories).build();
    }

    /** One ZWG booking of the given ticket types with code SAVE; the discount taken off each ticket. */
    @SuppressWarnings("unchecked")
    private List<BigDecimal> bookedDiscounts(BookingService service, UUID... categories) {
        CreateBookingRequestDTO r = new CreateBookingRequestDTO();
        r.setEventId(eventId);
        r.setCustomerName("Rufaro Moyo");
        r.setCurrency("ZWG");
        r.setPromoCode("save");
        List<CreateBookingRequestDTO.SeatItemRequest> seatList = new ArrayList<>();
        for (UUID c : categories) {
            CreateBookingRequestDTO.SeatItemRequest seat = new CreateBookingRequestDTO.SeatItemRequest();
            seat.setCategoryId(c);
            seatList.add(seat);
        }
        r.setSeats(seatList);
        service.createBooking(null, PHONE, r);
        ArgumentCaptor<List<BookingItem>> items = ArgumentCaptor.forClass(List.class);
        verify(itemRepo).saveAllAndFlush(items.capture());
        return items.getValue().stream().map(BookingItem::getDiscountAmount).toList();
    }

    @Test
    void ownPrices_theCheckShowsExactlyWhatTheBookingTakes() {
        eventSells(ZwgPrices.OWN_PRICES);
        BookingService service = bookingService();
        PromoCodeCheckDTO check = discounts(service).addTo(eventId, checked("FIXED", "0.55", List.of()));

        // General has no ZWG price: not sold in ZiG at own prices, so not listed.
        assertThat(check.getZwgDiscounts()).singleElement().satisfies(d -> {
            assertThat(d.getCategoryId()).isEqualTo(VIP);
            assertThat(d.getDiscountValue()).isEqualByComparingTo(bookedDiscounts(service, VIP).get(0));
            // 283 at the full price, 9.45 x 28.3 = 267.435 -> 267: 16 ZiG off.
            assertThat(d.getDiscountValue().toPlainString()).isEqualTo("16.00");
        });
    }

    @Test
    void officialRate_theCheckShowsExactlyWhatTheBookingTakes_perTicketType() {
        eventSells(ZwgPrices.OFFICIAL_RATE);
        BookingService service = bookingService();
        PromoCodeCheckDTO check = discounts(service).addTo(eventId, checked("FIXED", "0.55", List.of()));
        List<BigDecimal> booked = bookedDiscounts(service, VIP, GA);

        assertThat(check.getZwgDiscounts()).extracting(PromoCodeCheckDTO.ZwgDiscount::getCategoryId)
                .containsExactly(VIP, GA);
        assertThat(check.getZwgDiscounts().get(0).getDiscountValue()).isEqualByComparingTo(booked.get(0));
        assertThat(check.getZwgDiscounts().get(1).getDiscountValue()).isEqualByComparingTo(booked.get(1));
        // VIP: 268.30 -> 268, 9.45 x 26.83 = 253.54 -> 254: 14 off, not 0.55 x 26.83 = 14.76 -> 15.
        assertThat(check.getZwgDiscounts().get(0).getDiscountValue().toPlainString()).isEqualTo("14.00");
    }

    @Test
    void onlyTheTicketTypesTheCodeAppliesTo() {
        eventSells(ZwgPrices.OFFICIAL_RATE);
        PromoCodeCheckDTO check = discounts(bookingService()).addTo(eventId, checked("FIXED", "0.55", List.of(GA)));
        assertThat(check.getZwgDiscounts()).extracting(PromoCodeCheckDTO.ZwgDiscount::getCategoryId)
                .containsExactly(GA);
    }

    @Test
    void aCodeThatWouldMakeATicketFree_isLeftOutForThatType() {
        eventSells(ZwgPrices.OFFICIAL_RATE);
        PromoCodeCheckDTO check = discounts(bookingService()).addTo(eventId, checked("FIXED", "5.00", List.of()));
        assertThat(check.getZwgDiscounts()).extracting(PromoCodeCheckDTO.ZwgDiscount::getCategoryId)
                .containsExactly(VIP);   // General costs USD 4.00: the booking refuses 5.00 off it
    }

    @Test
    void noFigure_forAPercentCode_aUsdOnlyEvent_orAnUnreadableRate_andTheCheckNeverFails() {
        eventSells(ZwgPrices.OFFICIAL_RATE);
        assertThat(discounts(bookingService()).addTo(eventId, checked("PERCENT", "10", List.of()))
                .getZwgDiscounts()).isNull();

        eventSells(null);
        assertThat(discounts(bookingService()).addTo(eventId, checked("FIXED", "0.55", List.of()))
                .getZwgDiscounts()).isNull();

        eventSells(ZwgPrices.OFFICIAL_RATE);
        when(rates.rateFor("ZWG")).thenReturn(new LoyaltyExchangeRateClient.Unavailable("503"));
        assertThat(discounts(bookingService()).addTo(eventId, checked("FIXED", "0.55", List.of()))
                .getZwgDiscounts()).isNull();

        when(rates.rateFor("ZWG")).thenThrow(new IllegalStateException("boom"));
        assertThat(discounts(bookingService()).addTo(eventId, checked("FIXED", "0.55", List.of()))
                .getZwgDiscounts()).isNull();
    }
}
