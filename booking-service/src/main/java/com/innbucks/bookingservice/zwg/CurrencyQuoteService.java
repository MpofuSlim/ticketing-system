package com.innbucks.bookingservice.zwg;

import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.SeatServiceUnavailableException;
import com.innbucks.bookingservice.service.BookingService;
import com.innbucks.bookingservice.service.TicketFares;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The public quote ({@code GET /bookings/currencies/{eventId}}, TIC-180): an
 * event's ticket types, add-ons and fares in USD and, when it sells in ZWG now,
 * in ZWG through the same {@link ZwgPrices} converter a booking uses.
 *
 * <p>Display only, never a reservation. No transaction is opened: the event's
 * sales window (event-service), the ticket types (seat-service's public
 * listing, whose {@code currentPrice} is the tier on sale now) and, at the
 * official rate, InnRewards' rate are read and combined. An unknown or
 * unpublished event is the same 404 a booking answers; event-service not
 * answering is the same 503. ZWG not being offered (the switch off, no rate,
 * InnRewards not answering) never fails the quote: ZWG is simply left out.
 */
@Service
public class CurrencyQuoteService {

    static final String EVENT_UNCHECKED_MESSAGE = "We couldn't check this event just now. Please try again.";

    private final BookingService bookings;
    private final SeatServiceClient seats;
    private final ZwgCheckout zwgCheckout;

    public CurrencyQuoteService(BookingService bookings, SeatServiceClient seats,
                                @Nullable ZwgCheckout zwgCheckout) {
        this.bookings = bookings;
        this.seats = seats;
        this.zwgCheckout = zwgCheckout;
    }

    public CurrencyQuoteDTO quote(UUID eventId) {
        EventSalesWindowDTO window = bookings.liveSalesWindow(eventId);
        if (window == null || window.getStatus() == null) {
            throw new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, BookingService.TRY_AGAIN,
                    EVENT_UNCHECKED_MESSAGE, Map.of());
        }
        if (EventSalesWindowDTO.NOT_PUBLISHED.equals(window.getStatus())
                || EventSalesWindowDTO.NOT_FOUND.equals(window.getStatus())) {
            throw new ApiProblemException(HttpStatus.NOT_FOUND, BookingService.EVENT_NOT_FOUND, "Event not found",
                    Map.of());
        }
        ApiResult<List<CategoryLookupDTO>> answer = seats.categoriesForEvent(eventId);
        if (answer == null || answer.getData() == null) {
            throw new SeatServiceUnavailableException("seat-service is currently unavailable.");
        }

        Optional<ZwgCheckout.Offered> offered = zwgCheckout == null ? Optional.empty()
                : zwgCheckout.forQuote(window.getZwgPricing());
        ZwgPrices zwg = offered.map(ZwgCheckout.Offered::prices).orElse(null);
        String usd = zwgCheckout == null ? "USD" : zwgCheckout.cellCurrency();

        List<CurrencyQuoteDTO.Category> categories = new ArrayList<>(answer.getData().size());
        for (CategoryLookupDTO c : answer.getData()) {
            if (c == null || c.getSeatCategoryId() == null) {
                continue;
            }
            categories.add(category(c, zwg));
        }
        CurrencyQuoteDTO.Rate rate = zwg == null || zwg.ownPricesMode() ? null
                : new CurrencyQuoteDTO.Rate(zwg.ratePerUsd(), offered.get().rateEffectiveFrom());
        List<String> currencies = zwg == null ? List.of(usd) : List.of(usd, ZwgPrices.ZWG);
        return new CurrencyQuoteDTO(eventId, currencies, zwg == null ? null : zwg.mode(), rate,
                List.copyOf(categories));
    }

    static CurrencyQuoteDTO.Category category(CategoryLookupDTO c, @Nullable ZwgPrices zwg) {
        BigDecimal full = c.getPrice();
        BigDecimal current = c.getCurrentPrice() != null ? c.getCurrentPrice() : full;
        ZwgPrices.Rule rule = zwg != null && zwg.offers(c) ? zwg.forCategory(c) : null;

        List<CurrencyQuoteDTO.AddOn> addOns = new ArrayList<>();
        if (c.getAddOns() != null) {
            for (CategoryLookupDTO.AddOn a : c.getAddOns()) {
                addOns.add(new CurrencyQuoteDTO.AddOn(a.getId(), a.getName(), a.getPrice(),
                        rule == null ? null : rule.convert(a.getPrice())));
            }
        }
        List<CurrencyQuoteDTO.Fare> fares = new ArrayList<>();
        if (c.getFares() != null) {
            for (CategoryLookupDTO.Fare f : c.getFares()) {
                if (f == null || f.getFareType() == null) {
                    continue;
                }
                TicketFares.Fare fare = new TicketFares.Fare(f.getFareType().trim().toUpperCase(java.util.Locale.ROOT),
                        f.getName(), f.getPriceMode(), f.getAmount(), f.getPercent());
                BigDecimal inUsd = TicketFares.priceOf(fare, current);
                fares.add(new CurrencyQuoteDTO.Fare(fare.type(), f.getName(), inUsd,
                        rule == null ? null : rule.convert(inUsd)));
            }
        }
        CurrencyQuoteDTO.Price inZwg = rule == null ? null
                : new CurrencyQuoteDTO.Price(rule.convert(full), rule.convert(current));
        return new CurrencyQuoteDTO.Category(c.getSeatCategoryId(), c.getName(),
                new CurrencyQuoteDTO.Price(full, current), inZwg, List.copyOf(addOns), List.copyOf(fares));
    }
}
