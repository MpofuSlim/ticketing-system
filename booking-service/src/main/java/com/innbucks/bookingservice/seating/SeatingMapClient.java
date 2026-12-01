package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.ApprovedLayoutDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.UUID;

/**
 * event-service's public read of an approved seating layout version (TIC-6).
 *
 * <p>A client of its own, with NO fallback, so {@link SeatingMapReader} can
 * tell "not approved" (a 404) from "could not ask": the shared
 * {@code EventServiceClient}'s fallback turns both into the same null.
 */
@FeignClient(name = "event-service", contextId = "seatingMapClient")
public interface SeatingMapClient {

    @GetMapping("/seating-layouts/approved/{versionId}")
    ApiResult<ApprovedLayoutDTO> approved(@PathVariable("versionId") UUID versionId);
}
