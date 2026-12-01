package com.innbucks.bookingservice.client;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.AvailableSeatDTO;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.SeatLookupResponseDTO;
import com.innbucks.bookingservice.exception.SeatServiceUnavailableException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Invoked by Spring Cloud Circuit Breaker when calls to seat-service fail or
 * the breaker is open. Booking creation cannot proceed without seat data, so
 * we raise a typed exception rather than returning a degraded response — the
 * exception handler maps it to 503.
 */
@Component
@Slf4j
public class SeatServiceClientFallback implements SeatServiceClient {

    @Override
    public ApiResult<SeatLookupResponseDTO> lookupSeat(UUID id) {
        log.warn("seat-service lookupSeat fallback engaged (circuit breaker / call failure) seatId={}", id);
        throw new SeatServiceUnavailableException(
                "seat-service is currently unavailable. Please retry the booking shortly.");
    }

    @Override
    public ApiResult<CategoryLookupDTO> getCategory(UUID id) {
        log.warn("seat-service getCategory fallback engaged (circuit breaker / call failure) categoryId={}", id);
        throw new SeatServiceUnavailableException(
                "seat-service is currently unavailable. Please retry the booking shortly.");
    }

    @Override
    public ApiResult<List<CategoryLookupDTO>> categoriesForEvent(UUID eventId) {
        log.warn("seat-service categoriesForEvent fallback engaged (circuit breaker / call failure) eventId={}",
                eventId);
        throw new SeatServiceUnavailableException("seat-service is currently unavailable.");
    }

    @Override
    public ApiResult<List<CategoryLookupDTO>> categoriesForEvents(List<UUID> eventIds) {
        log.warn("seat-service categoriesForEvents fallback engaged (circuit breaker / call failure) events={}",
                eventIds == null ? 0 : eventIds.size());
        throw new SeatServiceUnavailableException("seat-service is currently unavailable.");
    }

    @Override
    public ApiResult<List<CategoryLookupDTO>> getCategoriesWithTiersEnding(String from, String to,
                                                                          String internalToken) {
        log.warn("seat-service getCategoriesWithTiersEnding fallback engaged (circuit breaker / call failure)");
        throw new SeatServiceUnavailableException("seat-service is currently unavailable.");
    }

    @Override
    public ApiResult<List<AvailableSeatDTO>> getAvailableSeats(UUID categoryId, int limit) {
        log.warn("seat-service getAvailableSeats fallback engaged (circuit breaker / call failure) categoryId={} limit={}",
                categoryId, limit);
        throw new SeatServiceUnavailableException(
                "seat-service is currently unavailable. Please retry the booking shortly.");
    }
}
