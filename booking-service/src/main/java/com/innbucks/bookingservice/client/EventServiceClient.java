package com.innbucks.bookingservice.client;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.AvailabilityResponseDTO;
import com.innbucks.bookingservice.dto.EventLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.dto.ScannerAccessDTO;
import com.innbucks.bookingservice.dto.SellerAccessDTO;
import com.innbucks.bookingservice.dto.SeriesDateIdsDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.UUID;

@FeignClient(
        name = "event-service",
        fallback = EventServiceClientFallback.class)
public interface EventServiceClient {

    @GetMapping("/events/{id}")
    ApiResult<EventLookupDTO> getEvent(@PathVariable("id") UUID id);

    // Internal full lookup INCLUDING tenantUserUuid. The public GET
    // /events/{id} strips that field for anonymous callers (A01 organizer-
    // enumeration hardening) — and a server-side Feign call IS anonymous, so
    // every ownership check and the tenant capture at booking creation must
    // read through this endpoint instead. Same X-Internal-Token contract as
    // the availability calls; also returns draft/rejected events so ownership
    // checks keep working after an event is unpublished.
    @GetMapping("/events/internal/{id}")
    ApiResult<EventLookupDTO> getEventInternal(
            @PathVariable("id") UUID id,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    // May this event be sold right now (event-service V15)? Asked before EVERY
    // booking, live. event-service answers an unknown event with status
    // NOT_FOUND, so the fallback's null data only ever means "could not ask",
    // which the booking refuses with a retryable 503: never sold unchecked.
    // The events cancelled at or after `since` (UTC), oldest first (event-service
    // V26, TIC-58): the cancellation job's catch-up read, so a hand-over that
    // never arrived is still acted on. With afterEventId (TIC-125) it is the next
    // page after that row, so many events cancelled at one instant page through. The fallback's null data = "could not
    // ask", and the job simply tries again next minute.
    @GetMapping("/events/internal/cancellations")
    ApiResult<List<com.innbucks.bookingservice.dto.CancelledEventDTO>> cancellations(
            @RequestParam("since") String since,
            @RequestParam(value = "afterEventId", required = false) java.util.UUID afterEventId,
            @RequestParam("limit") int limit,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    @GetMapping("/events/internal/sales-window")
    ApiResult<EventSalesWindowDTO> salesWindow(
            @RequestParam("eventId") UUID eventId,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    // May this super-app account scan this event (event-service V14 scanners)?
    // Asked before a super-app scan reads the ticket. The fallback returns null
    // data, which the scan answers with a retryable 503: an outage is not a
    // verdict, and an unverified scanner never redeems.
    @GetMapping("/events/internal/scanner-access")
    ApiResult<ScannerAccessDTO> scannerAccess(
            @RequestParam("userUuid") UUID userUuid,
            @RequestParam("eventId") UUID eventId,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    // May this account sell tickets for this event as a sales agent (event-
    // service team rows with Sell)? Asked live before every agent's box office
    // sale, with no transaction open. event-service always answers 200 (a
    // refusal is allowed=false), so the fallback's null data only ever means
    // "could not ask", which the sale refuses with a retryable 503: an
    // unverified seller never sells.
    @GetMapping("/events/internal/seller-access")
    ApiResult<SellerAccessDTO> sellerAccess(
            @RequestParam("accountUserUuid") UUID accountUserUuid,
            @RequestParam("eventId") UUID eventId,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    // A series' dates and owner (TIC-72), asked live before a report filtered
    // to a series. event-service always answers 200 (an unknown series is
    // found=false), so the fallback's null data only ever means "could not
    // ask", which the report refuses with a retryable 503.
    @GetMapping("/events/internal/series-dates")
    ApiResult<SeriesDateIdsDTO> seriesDates(
            @RequestParam("seriesId") UUID seriesId,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    // Decrements the event's stored availableTickets atomically. Called from
    // EventAvailabilityConsumeListener, after the commit that transitions a
    // booking to CONFIRMED (never inside that transaction).
    //
    // event-service enforces the X-Internal-Token shared secret on this path
    // as defence in depth on top of the gateway's event-availability-deny
    // rule. The same value lives in `innbucks.internal-api-token` (env var
    // INTERNAL_API_TOKEN) on both ends — see docker-compose.yml.
    @PatchMapping("/events/{id}/availability/consume")
    ApiResult<AvailabilityResponseDTO> consumeAvailability(
            @PathVariable("id") UUID id,
            @RequestParam("count") int count,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    // Inverse of consumeAvailability — increments the event's stored
    // availableTickets when a CONFIRMED booking is reversed (admin refund,
    // no-show, future real-payment failure compensation). Same X-Internal-Token
    // contract. Clamped to totalCapacity on the event-service side so a buggy
    // caller can't inflate available above the seat count; double-release
    // prevention lives on this side via Booking.availabilityReleased.
    @PatchMapping("/events/{id}/availability/release")
    ApiResult<AvailabilityResponseDTO> releaseAvailability(
            @PathVariable("id") UUID id,
            @RequestParam("count") int count,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    // The events that ENDED in [from, to) — the set an organizer is billed
    // commission on for that period. Commission is invoiced after an event has
    // run, so the billing period selects on the event's end rather than on when
    // its tickets sold, and booking-service holds no event dates of its own.
    //
    // `to` is EXCLUSIVE, matching the aggregation window it feeds.
    //
    // The fallback returns null rather than an empty list, and InvoiceService
    // treats the two differently: empty means "asked, nothing ended", null means
    // "could not ask". Billing an organizer on a list we failed to fetch would
    // silently under-bill them for a whole period, and the invoice would be
    // idempotency-keyed so the shortfall could never be corrected.
    @GetMapping("/events/internal/ended")
    ApiResult<List<UUID>> eventIdsEndedBetween(
            @RequestParam("from") String from,
            @RequestParam("to") String to,
            @RequestHeader("X-Internal-Token") String internalToken
    );
}
