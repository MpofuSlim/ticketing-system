package com.innbucks.bookingservice.client;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.AvailableSeatDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.SeatLookupResponseDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.UUID;

@FeignClient(
        name = "seat-service",
        fallback = SeatServiceClientFallback.class)
public interface SeatServiceClient {

    @GetMapping("/seats/{id}/lookup")
    ApiResult<SeatLookupResponseDTO> lookupSeat(@PathVariable("id") UUID id);

    // GA inventory model: fetch a category's capacity + price + eventId so
    // booking-service can seed its per-category counter, price the booking,
    // and validate the category belongs to the event — without picking a seat.
    @GetMapping("/seat-categories/{id}")
    ApiResult<CategoryLookupDTO> getCategory(@PathVariable("id") UUID id);

    // limit asks seat-service for at most N random AVAILABLE seats instead of
    // the whole pool — pulling every seat of a large category overran the 1s
    // circuit-breaker timeout and 503'd bookings. See BookingService.AVAILABLE_SAMPLE_SIZE.
    /**
     * S2S: the live categories with a price tier ending in [from, to) (ISO
     * instants), each with its full price and tier terms, for the tier-ending
     * reminder job ({@code TierEndingReminderJob}).
     */
    @GetMapping("/seat-categories/internal/price-tiers/ending")
    ApiResult<List<CategoryLookupDTO>> getCategoriesWithTiersEnding(
            @RequestParam("from") String from,
            @RequestParam("to") String to,
            @org.springframework.web.bind.annotation.RequestHeader("X-Internal-Token") String internalToken);

    /** An event's live ticket types (TIC-36: what a seating plan may sell). Public read. */
    @GetMapping("/seat-categories")
    ApiResult<List<CategoryLookupDTO>> categoriesForEvent(@RequestParam("eventId") UUID eventId);

    /** Up to 100 events' ticket types in one call, each carrying its eventId (TIC-36: apply to series dates). */
    @GetMapping("/seat-categories/by-events")
    ApiResult<List<CategoryLookupDTO>> categoriesForEvents(@RequestParam("eventIds") List<UUID> eventIds);

    @GetMapping("/seats/available")
    ApiResult<List<AvailableSeatDTO>> getAvailableSeats(@RequestParam("categoryId") UUID categoryId,
                                                        @RequestParam("limit") int limit);
}
