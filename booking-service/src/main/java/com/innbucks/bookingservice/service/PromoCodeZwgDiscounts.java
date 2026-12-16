package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.dto.promo.PromoCodeCheckDTO;
import com.innbucks.bookingservice.entity.PromoCode;
import com.innbucks.bookingservice.zwg.ZwgCheckout;
import com.innbucks.bookingservice.zwg.ZwgPrices;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A FIXED promo code's discount in ZiG for the public check (TIC-181):
 * {@code discountValue} is USD, and a ZWG booking takes a different,
 * whole-ZiG figure off each ticket. For each ticket type the code applies to
 * and that is sold in ZiG right now, this is exactly what {@code POST /bookings}
 * takes off one ticket of that type in a ZWG booking at the price on sale now
 * and the standard fare: the same {@link PromoCodes#discountOn} in USD, then
 * the same {@link ZwgPrices.Rule#discountOf} into ZiG.
 *
 * <p>Best-effort and read with no transaction open: the event's live sales
 * window (event-service), its ticket types (seat-service's listing, whose
 * {@code currentPrice} is the tier on sale now) and, at the official rate,
 * InnRewards' rate. Anything that cannot be read leaves the figures out;
 * the check itself never fails because of them.
 */
@Slf4j
@Component
public class PromoCodeZwgDiscounts {

    private final BookingService bookings;
    private final SeatServiceClient seats;
    private final ObjectProvider<ZwgCheckout> zwgCheckout;

    public PromoCodeZwgDiscounts(BookingService bookings, SeatServiceClient seats,
                                 ObjectProvider<ZwgCheckout> zwgCheckout) {
        this.bookings = bookings;
        this.seats = seats;
        this.zwgCheckout = zwgCheckout;
    }

    /** Sets {@code zwgDiscounts} on a checked FIXED code when the event sells in ZiG now; else leaves it null. */
    public PromoCodeCheckDTO addTo(UUID eventId, PromoCodeCheckDTO check) {
        if (check == null || !PromoCode.DiscountType.FIXED.name().equals(check.getDiscountType())
                || check.getDiscountValue() == null) {
            return check;
        }
        try {
            List<PromoCodeCheckDTO.ZwgDiscount> found = forFixedCode(eventId, check.getDiscountValue(),
                    check.getCategoryIds());
            if (!found.isEmpty()) {
                check.setZwgDiscounts(found);
            }
        } catch (RuntimeException e) {
            log.warn("Promo check: ZiG discounts left out eventId={} reason={}", eventId, e.toString());
        }
        return check;
    }

    List<PromoCodeCheckDTO.ZwgDiscount> forFixedCode(UUID eventId, BigDecimal usdOff, List<UUID> categoryIds) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("remote reads must run with no transaction open");
        }
        ZwgCheckout checkout = zwgCheckout.getIfAvailable();
        if (checkout == null || !checkout.enabled()) {
            return List.of();
        }
        EventSalesWindowDTO window = bookings.liveSalesWindow(eventId);
        if (window == null || window.getZwgPricing() == null) {
            return List.of();
        }
        Optional<ZwgCheckout.Offered> offered = checkout.forQuote(window.getZwgPricing());
        if (offered.isEmpty()) {
            return List.of();
        }
        ZwgPrices zwg = offered.get().prices();
        ApiResult<List<CategoryLookupDTO>> answer = seats.categoriesForEvent(eventId);
        if (answer == null || answer.getData() == null) {
            return List.of();
        }
        java.util.Set<UUID> only = categoryIds == null || categoryIds.isEmpty() ? null : new HashSet<>(categoryIds);
        List<PromoCodeCheckDTO.ZwgDiscount> out = new ArrayList<>();
        for (CategoryLookupDTO c : answer.getData()) {
            if (c == null || c.getSeatCategoryId() == null || (only != null && !only.contains(c.getSeatCategoryId()))
                    || !zwg.offers(c)) {
                continue;
            }
            BigDecimal discount = zwgDiscountOn(zwg, c, usdOff);
            if (discount != null) {
                out.add(new PromoCodeCheckDTO.ZwgDiscount(c.getSeatCategoryId(), discount));
            }
        }
        return out;
    }

    /**
     * What a ZWG booking takes off one standard ticket of this type: the USD
     * discount on the price on sale now ({@code currentPrice}, else the full
     * price), carried into ZiG. Null when the code would take the ticket to
     * nothing (the booking refuses it, PROMO_CODE_TOO_LARGE).
     */
    static BigDecimal zwgDiscountOn(ZwgPrices zwg, CategoryLookupDTO c, BigDecimal usdOff) {
        BigDecimal usdPrice = c.getCurrentPrice() != null ? c.getCurrentPrice() : c.getPrice();
        if (usdPrice == null || usdPrice.signum() <= 0) {
            return null;
        }
        BigDecimal usdDiscount;
        try {
            usdDiscount = PromoCodes.discountOn(PromoCode.DiscountType.FIXED, usdOff, usdPrice);
        } catch (com.innbucks.bookingservice.exception.ApiProblemException tooLarge) {
            return null;
        }
        return zwg.forCategory(c).discountOf(usdPrice, usdDiscount);
    }
}
