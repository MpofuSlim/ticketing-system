package com.innbucks.eventservice.controller;

import com.innbucks.eventservice.dto.ApiResult;
import com.innbucks.eventservice.dto.EventResponseDTO;
import com.innbucks.eventservice.dto.lifecycle.CancelEventRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.CancelledEventDTO;
import com.innbucks.eventservice.dto.lifecycle.EventCancellationDTO;
import com.innbucks.eventservice.dto.lifecycle.PauseSalesRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.PostponeEventRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.TicketLimitRequestDTO;
import com.innbucks.eventservice.dto.lifecycle.QueueRequestDTO;
import com.innbucks.eventservice.service.EventLifecycleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Cancelling and postponing an event (TIC-58), and booking-service's
 * catch-up read of cancellations. See {@link EventLifecycleService}.
 */
@RestController
@RequestMapping("/events")
@Tag(name = "Events: cancel and postpone", description = "Cancel an event (every buyer is refunded) or move it "
        + "to a new time in place.")
@Slf4j
public class EventLifecycleController {

    private final EventLifecycleService lifecycle;
    private final String expectedInternalToken;

    public EventLifecycleController(EventLifecycleService lifecycle,
                                    @Value("${innbucks.internal-api-token:}") String expectedInternalToken) {
        this.lifecycle = lifecycle;
        this.expectedInternalToken = expectedInternalToken;
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER')")
    @Operation(summary = "Cancel an event",
            description = """
                    Cancels the event for good. From this moment it sells nothing, on any channel. Every booking
                    is cancelled, and every paid booking gets a refund-owed record: InnBucks pays online
                    payments back, the organizer pays box-office cash back. Each buyer is messaged with the
                    amount and how it comes back. The event stays readable by id (salesStatus CANCELLED) so
                    buyers can see what happened; it drops out of every public list.

                    Who: the event's organizer, SUPER_ADMIN, PRODUCT_MANAGER. No approval is needed.

                    Calling it again on a cancelled event changes nothing and answers 200 with the same event,
                    so a console that lost the first answer can simply retry.

                    `data.bookings.status`: DONE (all bookings handled), IN_PROGRESS (a large event; it finishes
                    by itself within minutes) or PENDING (the booking side was busy; it catches up by itself
                    within minutes). There is nothing for the organizer to do in any case.

                    A series date (TIC-125) is cancelled the same way, on its own; the rest of the series goes on
                    and never makes that date again. To cancel the rest of a series, use
                    POST /events/series/{seriesId}/cancel. The series itself (its template) is refused here.
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Cancelled", content = @Content(examples =
            @ExampleObject(name = "Cancelled", value = """
                    {"code":"200 OK","message":"Event cancelled","data":{
                      "event":{"eventId":"0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b","title":"Jazz Night",
                        "venue":"Reps Theatre, Harare","startDateTime":"2026-12-05T19:00:00+02:00",
                        "endDateTime":"2026-12-05T23:00:00+02:00","salesStatus":"CANCELLED","active":false,
                        "cancelledAt":"2026-11-30T09:15:00+02:00",
                        "cancellationReason":"The headline act is ill and the venue cannot offer another date.",
                        "cancelledBy":"organizer@example.com"},
                      "bookings":{"status":"DONE","cancelled":212,"refundsOwed":180}}}
                    """))),
            @ApiResponse(responseCode = "400", description = "No reason", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"Validation failed",
                     "data":{"reason":"Say why the event is cancelled. The buyers are told."}}
                    """))),
            @ApiResponse(responseCode = "403", description = "Not the event's organizer", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"403 FORBIDDEN","message":"You are not authorized to cancel this event","data":null}
                    """))),
            @ApiResponse(responseCode = "404", description = "No such event", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"Event not found","data":null}
                    """))),
            @ApiResponse(responseCode = "409", description = "Ended, or the series itself", content = @Content(examples = {
                    @ExampleObject(name = "Ended", value = """
                            {"code":"409 CONFLICT","message":"This event has already ended. It can't be cancelled.",
                             "data":{"errorCode":"EVENT_ENDED"}}
                            """),
                    @ExampleObject(name = "Series itself", value = """
                            {"code":"409 CONFLICT","message":"This is the series itself. Cancel one of its dates, or cancel the rest of the series.",
                             "data":{"errorCode":"SERIES_EVENT"}}
                            """)}))
    })
    public ResponseEntity<ApiResult<EventCancellationDTO>> cancel(
            @Parameter(description = "Event UUID") @PathVariable UUID id,
            @Valid @RequestBody CancelEventRequestDTO request) {
        log.info("POST /events/{}/cancel", id);
        return ResponseEntity.ok(ApiResult.ok("Event cancelled", lifecycle.cancel(id, request)));
    }

    @PostMapping("/{id}/postpone")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER')")
    @Operation(summary = "Postpone an event",
            description = """
                    Moves the event to a new time IN PLACE: same event, same tickets, same QR codes, and it keeps
                    selling. The start before the first postponement is kept (originalStartDateTime).

                    Times are the market's local time as typed, like PUT /events/{id}. The new start must be in
                    the future and the end after it. A sales end, when the event has one, moves by the same
                    distance as the start, never past the new end.

                    `refundWindowDays` is the organizer's choice: for that many days from now (never past the new
                    start), a buyer who bought before the postponement may ask for their money back from their
                    ticket. 0 = no refunds.

                    Every buyer is messaged with the new time and, when there is one, the refund deadline.

                    A series date (TIC-125) is postponed the same way, on its own: from then on it keeps its own
                    time when the series' times change, and the series never makes another date at the time it
                    left. It can't move onto a time another date of the series already has (409
                    SERIES_SLOT_TAKEN).
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Postponed", content = @Content(examples =
            @ExampleObject(name = "Postponed", value = """
                    {"code":"200 OK","message":"Event postponed","data":{
                      "eventId":"0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b","title":"Jazz Night",
                      "startDateTime":"2026-12-19T19:00:00+02:00","endDateTime":"2026-12-19T23:00:00+02:00",
                      "salesStatus":"ON_SALE","active":true,
                      "postponedAt":"2026-11-30T09:15:00+02:00",
                      "originalStartDateTime":"2026-12-05T19:00:00+02:00",
                      "originalEndDateTime":"2026-12-05T23:00:00+02:00",
                      "postponementReason":"The venue flooded. Same line-up, same seats.",
                      "refundWindowUntil":"2026-12-14T09:15:00+02:00"}}
                    """))),
            @ApiResponse(responseCode = "400", description = "Bad times or window", content = @Content(examples = {
                    @ExampleObject(name = "Start in the past", value = """
                            {"code":"400 BAD_REQUEST","message":"The new start must be in the future.","data":null}
                            """),
                    @ExampleObject(name = "Same time", value = """
                            {"code":"400 BAD_REQUEST","message":"That is already the event's date and time.","data":null}
                            """),
                    @ExampleObject(name = "Field", value = """
                            {"code":"400 BAD_REQUEST","message":"Validation failed",
                             "data":{"refundWindowDays":"Say how many days buyers have to ask for a refund (0 for none)"}}
                            """)})),
            @ApiResponse(responseCode = "403", description = "Not the event's organizer", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"403 FORBIDDEN","message":"You are not authorized to postpone this event","data":null}
                    """))),
            @ApiResponse(responseCode = "404", description = "No such event", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"Event not found","data":null}
                    """))),
            @ApiResponse(responseCode = "409", description = "Cancelled, ended, the series itself, or a time "
                    + "another series date has",
                    content = @Content(examples = {
                            @ExampleObject(name = "Cancelled", value = """
                                    {"code":"409 CONFLICT","message":"This event has been cancelled. It can't be changed.",
                                     "data":{"errorCode":"EVENT_CANCELLED"}}
                                    """),
                            @ExampleObject(name = "Ended", value = """
                                    {"code":"409 CONFLICT","message":"This event has already ended. It can't be postponed.",
                                     "data":{"errorCode":"EVENT_ENDED"}}
                                    """),
                            @ExampleObject(name = "Time taken", value = """
                                    {"code":"409 CONFLICT","message":"Another date in this series already starts at that time. Pick another time.",
                                     "data":{"errorCode":"SERIES_SLOT_TAKEN"}}
                                    """)}))
    })
    public ResponseEntity<ApiResult<EventResponseDTO>> postpone(
            @Parameter(description = "Event UUID") @PathVariable UUID id,
            @Valid @RequestBody PostponeEventRequestDTO request) {
        log.info("POST /events/{}/postpone", id);
        return ResponseEntity.ok(ApiResult.ok("Event postponed", lifecycle.postpone(id, request)));
    }

    @PostMapping("/{id}/pause-sales")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER')")
    @Operation(summary = "Pause ticket sales for an event",
            description = """
                    Stops NEW bookings for the event, on every channel (app, website, box office, sales agents),
                    until sales are resumed. The event stays listed with salesStatus SALES_PAUSED, every ticket
                    already sold stays valid, and a buyer who was already paying for a hold may still finish.
                    Booking-service answers a new booking 409 SALES_PAUSED.

                    `reason` is optional and shown to buyers on the event page. Nobody is messaged.

                    Who: the event's organizer, SUPER_ADMIN, PRODUCT_MANAGER. Works on a one-off event or one
                    date of a series; to pause a whole series use POST /events/series/{seriesId}/pause. Calling
                    it on an event already paused changes nothing.
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Paused", content = @Content(examples =
            @ExampleObject(name = "Paused", value = """
                    {"code":"200 OK","message":"Ticket sales paused","data":{
                      "eventId":"0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b","title":"Jazz Night",
                      "startDateTime":"2026-12-05T19:00:00+02:00","endDateTime":"2026-12-05T23:00:00+02:00",
                      "salesStatus":"SALES_PAUSED","active":true,
                      "salesPausedAt":"2026-12-01T10:00:00+02:00",
                      "salesPauseReason":"We are adding more seats. Back on sale soon."}}
                    """))),
            @ApiResponse(responseCode = "400", description = "Reason too long", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"Validation failed",
                     "data":{"reason":"Keep the reason under 500 characters."}}
                    """))),
            @ApiResponse(responseCode = "403", description = "Not the event's organizer", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"403 FORBIDDEN","message":"You are not authorized to pause sales for this event","data":null}
                    """))),
            @ApiResponse(responseCode = "404", description = "No such event", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"Event not found","data":null}
                    """))),
            @ApiResponse(responseCode = "409", description = "Cancelled, ended, or the series itself",
                    content = @Content(examples = {
                            @ExampleObject(name = "Cancelled", value = """
                                    {"code":"409 CONFLICT","message":"This event has been cancelled. It can't be changed.",
                                     "data":{"errorCode":"EVENT_CANCELLED"}}
                                    """),
                            @ExampleObject(name = "Ended", value = """
                                    {"code":"409 CONFLICT","message":"This event has already ended. Its sales can't be paused.",
                                     "data":{"errorCode":"EVENT_ENDED"}}
                                    """),
                            @ExampleObject(name = "Series itself", value = """
                                    {"code":"409 CONFLICT","message":"This is the series itself. Pause one of its dates, or pause the whole series.",
                                     "data":{"errorCode":"SERIES_EVENT"}}
                                    """)}))
    })
    public ResponseEntity<ApiResult<EventResponseDTO>> pauseSales(
            @Parameter(description = "Event UUID") @PathVariable UUID id,
            @Valid @RequestBody(required = false) PauseSalesRequestDTO request) {
        log.info("POST /events/{}/pause-sales", id);
        return ResponseEntity.ok(ApiResult.ok("Ticket sales paused", lifecycle.pauseSales(id, request)));
    }

    @PutMapping("/{id}/ticket-limit")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','PRODUCT_MANAGER')")
    @Operation(summary = "Set the most tickets one buyer may hold or buy (high-demand events)",
            description = """
                    For a high-demand event, InnBucks caps how many tickets one buyer may hold or buy. A buyer
                    is their phone number, and their email too when they give one; paid and unpaid tickets count
                    together, and each phone may have only one unpaid booking for the event at a time.
                    Booking-service enforces it on the Super app and Ticketize web. The box office and sales
                    agents are not limited.

                    `maxTicketsPerPhone` 1 to 100; null or absent removes the limit. The event shows it as
                    `maxTicketsPerPhone`.

                    A limit can be SET or LOWERED only before ticket sales open, so early buyers are never held
                    to a looser rule than later ones; it can be RAISED or REMOVED at any time. On a series
                    template it is copied to the dates made afterwards.

                    Who: SUPER_ADMIN and PRODUCT_MANAGER.
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Saved", content = @Content(examples =
            @ExampleObject(name = "Limit set", value = """
                    {"code":"200 OK","message":"Ticket limit saved","data":{
                      "eventId":"0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b","title":"Dynamos v Highlanders",
                      "startDateTime":"2026-12-20T15:00:00+02:00","endDateTime":"2026-12-20T17:00:00+02:00",
                      "salesStartDateTime":"2026-12-10T09:00:00+02:00",
                      "salesStatus":"NOT_YET_ON_SALE","active":true,"maxTicketsPerPhone":4}}
                    """))),
            @ApiResponse(responseCode = "400", description = "Out of range", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"Validation failed",
                     "data":{"maxTicketsPerPhone":"The limit can be at most 100 tickets."}}
                    """))),
            @ApiResponse(responseCode = "403", description = "Not InnBucks staff", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"403 FORBIDDEN","message":"Forbidden - you do not have the required role (EVENT_ORGANIZER or SUPER_ADMIN)","data":null}
                    """))),
            @ApiResponse(responseCode = "404", description = "No such event", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"Event not found","data":null}
                    """))),
            @ApiResponse(responseCode = "409", description = "Sales open, cancelled or ended",
                    content = @Content(examples = {
                            @ExampleObject(name = "Sales already open", value = """
                                    {"code":"409 CONFLICT","message":"Ticket sales for this event are already open. The limit can be raised or removed now, but not set or lowered.",
                                     "data":{"errorCode":"SALES_ALREADY_OPEN"}}
                                    """),
                            @ExampleObject(name = "Cancelled", value = """
                                    {"code":"409 CONFLICT","message":"This event has been cancelled. It can't be changed.",
                                     "data":{"errorCode":"EVENT_CANCELLED"}}
                                    """),
                            @ExampleObject(name = "Ended", value = """
                                    {"code":"409 CONFLICT","message":"This event has already ended. Its ticket limit can't be changed.",
                                     "data":{"errorCode":"EVENT_ENDED"}}
                                    """)}))
    })
    public ResponseEntity<ApiResult<EventResponseDTO>> setTicketLimit(
            @Parameter(description = "Event UUID") @PathVariable UUID id,
            @Valid @RequestBody(required = false) TicketLimitRequestDTO request) {
        log.info("PUT /events/{}/ticket-limit", id);
        return ResponseEntity.ok(ApiResult.ok("Ticket limit saved", lifecycle.setTicketLimit(id, request)));
    }

    @PutMapping("/{id}/zwg-pricing")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER')")
    @Operation(summary = "Choose whether the event also sells in ZWG",
            description = """
                    TIC-180. `zwgPricing`:
                    - `NONE` (or null, or left out): USD only. Every event starts here.
                    - `OFFICIAL_RATE`: buyers may also pay in ZWG, at the USD prices converted at InnBucks' official
                      rate, fixed when the tickets are held and rounded to whole ZiG.
                    - `OWN_PRICES`: buyers may also pay in ZWG, at the ZWG price set on each ticket type
                      (`PUT /seat-categories/{id}/zwg-price`). Price tiers, fixed fares, add-ons and fixed promo
                      discounts follow that ticket type's ratio to its USD price, rounded to whole ZiG. A ticket
                      type with no ZWG price is sold in USD only.

                    The event shows it as `zwgPricing` (absent: USD only). It may change at any time before the
                    event ends; a booking already made keeps its currency and price. On a series template it is
                    copied to the dates made afterwards.

                    Who: the event's organizer, SUPER_ADMIN and PRODUCT_MANAGER.
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Saved", content = @Content(examples =
            @ExampleObject(name = "Own ZWG prices", value = """
                    {"code":"200 OK","message":"Currencies saved","data":{
                      "eventId":"0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b","title":"Dynamos v Highlanders",
                      "startDateTime":"2026-12-20T15:00:00+02:00","endDateTime":"2026-12-20T17:00:00+02:00",
                      "salesStatus":"ON_SALE","active":true,"zwgPricing":"OWN_PRICES"}}
                    """))),
            @ApiResponse(responseCode = "400", description = "Not a known setting", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"Validation failed",
                     "data":{"zwgPricing":"Use NONE, OFFICIAL_RATE or OWN_PRICES."}}
                    """))),
            @ApiResponse(responseCode = "403", description = "Not this event's organizer or InnBucks staff",
                    content = @Content(examples = @ExampleObject(value = """
                    {"code":"403 FORBIDDEN","message":"You are not authorized to change the currencies of this event","data":null}
                    """))),
            @ApiResponse(responseCode = "404", description = "No such event", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"Event not found","data":null}
                    """))),
            @ApiResponse(responseCode = "409", description = "Cancelled or ended",
                    content = @Content(examples = {
                            @ExampleObject(name = "Cancelled", value = """
                                    {"code":"409 CONFLICT","message":"This event has been cancelled. It can't be changed.",
                                     "data":{"errorCode":"EVENT_CANCELLED"}}
                                    """),
                            @ExampleObject(name = "Ended", value = """
                                    {"code":"409 CONFLICT","message":"This event has already ended. Its currencies can't be changed.",
                                     "data":{"errorCode":"EVENT_ENDED"}}
                                    """)}))
    })
    public ResponseEntity<ApiResult<EventResponseDTO>> setZwgPricing(
            @Parameter(description = "Event UUID") @PathVariable UUID id,
            @RequestBody(required = false) com.innbucks.eventservice.dto.lifecycle.ZwgPricingRequestDTO request) {
        log.info("PUT /events/{}/zwg-pricing", id);
        return ResponseEntity.ok(ApiResult.ok("Currencies saved", lifecycle.setZwgPricing(id, request)));
    }

    @PutMapping("/{id}/queue")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','PRODUCT_MANAGER')")
    @Operation(summary = "Switch a high-demand event's on-sale queue on or off, or change its rate",
            description = """
                    With a queue, buyers on the Super app and Ticketize web join it (POST
                    /bookings/queue/{eventId}) and book only with the admission pass it gives them when their
                    turn comes. The queue opens when ticket sales open (salesStartDateTime): everyone who joins
                    before is put in a random order at the open, then it is first come, first served. The box
                    office and sales agents never queue.

                    `admitPerMinute` 1 to 100000: how many people it lets through a minute. Null or absent
                    switches it off (bookings then need no pass). The event shows it as
                    `queue: { opensAt, admitPerMinute }`.

                    Switching it ON needs a sales start still in the future. The rate can change, and the
                    queue can be switched off, at any time (to slow the line, or to let everyone in).

                    Who: SUPER_ADMIN and PRODUCT_MANAGER.
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Saved", content = @Content(examples =
            @ExampleObject(name = "Queue on", value = """
                    {"code":"200 OK","message":"Queue saved","data":{
                      "eventId":"0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b","title":"Dynamos v Highlanders",
                      "salesStartDateTime":"2026-12-10T09:00:00+02:00","salesStatus":"NOT_YET_ON_SALE",
                      "active":true,"maxTicketsPerPhone":4,
                      "queue":{"opensAt":"2026-12-10T09:00:00+02:00","admitPerMinute":300}}}
                    """))),
            @ApiResponse(responseCode = "400", description = "Out of range", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"Validation failed",
                     "data":{"admitPerMinute":"The queue must let at least 1 person through a minute."}}
                    """))),
            @ApiResponse(responseCode = "403", description = "Not InnBucks staff", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"403 FORBIDDEN","message":"Forbidden - you do not have the required role (EVENT_ORGANIZER or SUPER_ADMIN)","data":null}
                    """))),
            @ApiResponse(responseCode = "404", description = "No such event", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"Event not found","data":null}
                    """))),
            @ApiResponse(responseCode = "409", description = "No future sales start, cancelled or ended",
                    content = @Content(examples = {
                            @ExampleObject(name = "No future sales start", value = """
                                    {"code":"409 CONFLICT","message":"The queue opens when ticket sales open. Set a sales start in the future first, then switch the queue on.",
                                     "data":{"errorCode":"QUEUE_NEEDS_SALES_START"}}
                                    """),
                            @ExampleObject(name = "Cancelled", value = """
                                    {"code":"409 CONFLICT","message":"This event has been cancelled. It can't be changed.",
                                     "data":{"errorCode":"EVENT_CANCELLED"}}
                                    """),
                            @ExampleObject(name = "Ended", value = """
                                    {"code":"409 CONFLICT","message":"This event has already ended. Its queue can't be changed.",
                                     "data":{"errorCode":"EVENT_ENDED"}}
                                    """)}))
    })
    public ResponseEntity<ApiResult<EventResponseDTO>> setQueue(
            @Parameter(description = "Event UUID") @PathVariable UUID id,
            @Valid @RequestBody(required = false) QueueRequestDTO request) {
        log.info("PUT /events/{}/queue", id);
        return ResponseEntity.ok(ApiResult.ok("Queue saved", lifecycle.setQueue(id, request)));
    }

    @PostMapping("/{id}/resume-sales")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER')")
    @Operation(summary = "Resume ticket sales for an event",
            description = """
                    Lifts the event's own sales pause: it sells again under its normal sales times (it may then
                    read ON_SALE, NOT_YET_ON_SALE or SALES_CLOSED). A date paused with its whole series is 409
                    SERIES_PAUSED: resume the series with POST /events/series/{seriesId}/resume. Calling it on an
                    event that isn't paused changes nothing. No body.
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Resumed", content = @Content(examples =
            @ExampleObject(name = "Resumed", value = """
                    {"code":"200 OK","message":"Ticket sales resumed","data":{
                      "eventId":"0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b","title":"Jazz Night",
                      "startDateTime":"2026-12-05T19:00:00+02:00","endDateTime":"2026-12-05T23:00:00+02:00",
                      "salesStatus":"ON_SALE","active":true}}
                    """))),
            @ApiResponse(responseCode = "403", description = "Not the event's organizer", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"403 FORBIDDEN","message":"You are not authorized to resume sales for this event","data":null}
                    """))),
            @ApiResponse(responseCode = "404", description = "No such event", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"Event not found","data":null}
                    """))),
            @ApiResponse(responseCode = "409", description = "Paused with its series, cancelled, or the series itself",
                    content = @Content(examples = {
                            @ExampleObject(name = "Paused with its series", value = """
                                    {"code":"409 CONFLICT","message":"This date is paused with its whole series. Resume the series to sell it again.",
                                     "data":{"errorCode":"SERIES_PAUSED"}}
                                    """),
                            @ExampleObject(name = "Cancelled", value = """
                                    {"code":"409 CONFLICT","message":"This event has been cancelled. It can't be changed.",
                                     "data":{"errorCode":"EVENT_CANCELLED"}}
                                    """)}))
    })
    public ResponseEntity<ApiResult<EventResponseDTO>> resumeSales(
            @Parameter(description = "Event UUID") @PathVariable UUID id) {
        log.info("POST /events/{}/resume-sales", id);
        return ResponseEntity.ok(ApiResult.ok("Ticket sales resumed", lifecycle.resumeSales(id)));
    }

    @GetMapping("/internal/cancellations")
    @SecurityRequirements()
    @Operation(summary = "Cancelled events (internal)",
            description = "booking-service's catch-up read (X-Internal-Token): events cancelled at or after "
                    + "`since` (UTC), oldest first (then by event id), at most `limit` (1..500). To read the next "
                    + "page, pass the last row's `cancelledAt` as `since` and its `eventId` as `afterEventId`. "
                    + "Edge-denied by the gateway.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value = """
                    {"code":"200 OK","message":"Cancelled events","data":[
                      {"eventId":"0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b",
                       "organizerUuid":"4f1e2d3c-5b6a-4789-8a9b-0c1d2e3f4a5b","title":"Jazz Night",
                       "startDateTime":"2026-12-05T17:00:00Z","cancelledAt":"2026-11-30T07:15:00Z",
                       "reason":"The headline act is ill and the venue cannot offer another date."}]}
                    """))),
            @ApiResponse(responseCode = "401", content = @Content(examples = @ExampleObject(value = """
                    {"code":"401 UNAUTHORIZED","message":"Missing or invalid X-Internal-Token","data":null}
                    """)))
    })
    public ResponseEntity<ApiResult<List<CancelledEventDTO>>> cancellations(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime since,
            @RequestParam(required = false) UUID afterEventId,
            @RequestParam(defaultValue = "200") int limit) {
        if (!authorized(internalToken)) {
            log.warn("Unauthorized GET /events/internal/cancellations");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Missing or invalid X-Internal-Token"));
        }
        return ResponseEntity.ok(ApiResult.ok("Cancelled events", lifecycle.cancelledSince(since, afterEventId, limit)));
    }

    private boolean authorized(String presented) {
        if (expectedInternalToken == null || expectedInternalToken.isBlank() || presented == null) {
            return false;
        }
        return MessageDigest.isEqual(expectedInternalToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}
