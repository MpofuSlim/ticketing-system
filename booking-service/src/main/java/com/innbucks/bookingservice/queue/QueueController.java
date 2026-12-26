package com.innbucks.bookingservice.queue;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.exception.BadRequestException;
import com.innbucks.bookingservice.service.BookingService;
import com.innbucks.bookingservice.util.MsisdnValidator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The on-sale queue for high-demand events (TIC-52): join with a phone number,
 * check your place, and book with the admission pass when it is your turn.
 * Guests only, no session. The queue token and the pass travel in headers,
 * never in a URL.
 */
@RestController
@RequestMapping("/bookings/queue")
@Tag(name = "On-sale queue", description = "Join a high-demand event's queue and get an admission pass (TIC-52)")
public class QueueController {

    private final QueueService queue;
    private final BookingService bookings;

    @Value("${innbucks.country:ZW}")
    private String deploymentCountry;

    public QueueController(QueueService queue, BookingService bookings) {
        this.queue = queue;
        this.bookings = bookings;
    }

    @PostMapping("/{eventId}")
    @Operation(summary = "Join an event's queue",
            description = """
                    For an event whose `queue` is set. Join with the phone number you will book with; keep the
                    `queueToken` and check your place with GET /bookings/queue/{eventId}. Everyone who joins
                    before the queue opens is put in a random order at the open; after it, first come, first
                    served. One place per phone number: joining again with your token returns your place, and
                    without it is 409 ALREADY_IN_QUEUE (unless your turn has ended, when you join again at the
                    back). A queue holds a limited number of buyers: 409 QUEUE_FULL means there is no room right
                    now, so ask again after `retryAfterSeconds`. No sign-in.
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "In the queue", content = @Content(examples = {
                    @ExampleObject(name = "Before the open", value = """
                            {"code":"200 OK","message":"You're in the queue","data":{
                              "status":"WAITING_FOR_OPEN","opensAt":"2026-12-10T09:00:00+02:00",
                              "pollAfterSeconds":60,"queueToken":"3f1c2b4a5d6e4f708a91b2c3d4e5f607"}}
                            """),
                    @ExampleObject(name = "After the open", value = """
                            {"code":"200 OK","message":"You're in the queue","data":{
                              "status":"WAITING","position":1532,"estimatedWaitSeconds":307,
                              "pollAfterSeconds":30,"queueToken":"3f1c2b4a5d6e4f708a91b2c3d4e5f607"}}
                            """)})),
            @ApiResponse(responseCode = "400", description = "Bad phone number", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"That phone number doesn't look valid. Please enter it in full international format, e.g. +263772000000.","data":null}
                    """))),
            @ApiResponse(responseCode = "404", description = "No such event, or no queue", content = @Content(examples = {
                    @ExampleObject(name = "No queue", value = """
                            {"code":"404 NOT_FOUND","message":"This event has no queue. Book your tickets directly.",
                             "data":{"errorCode":"NO_QUEUE"}}
                            """),
                    @ExampleObject(name = "No event", value = """
                            {"code":"404 NOT_FOUND","message":"Event not found.","data":{"errorCode":"EVENT_NOT_FOUND"}}
                            """)})),
            @ApiResponse(responseCode = "409", description = "Already in line, no room, or not on sale", content = @Content(examples = {
                    @ExampleObject(name = "Already in line", value = """
                            {"code":"409 CONFLICT","message":"This phone number is already in the queue for this event. Carry on from the device you joined on.",
                             "data":{"errorCode":"ALREADY_IN_QUEUE"}}
                            """),
                    @ExampleObject(name = "Full", value = """
                            {"code":"409 CONFLICT","message":"The queue for this event is full right now. Please try again in a few minutes.",
                             "data":{"errorCode":"QUEUE_FULL","retryAfterSeconds":60}}
                            """),
                    @ExampleObject(name = "Closed", value = """
                            {"code":"409 CONFLICT","message":"Tickets for this event are not on sale, so its queue is closed.",
                             "data":{"errorCode":"QUEUE_CLOSED"}}
                            """)})),
            @ApiResponse(responseCode = "503", description = "Not answering", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"503 SERVICE_UNAVAILABLE","message":"The queue isn't answering just now. Please try again in a moment.",
                     "data":{"errorCode":"QUEUE_UNAVAILABLE"}}
                    """)))
    })
    public ResponseEntity<ApiResult<QueueStandingDTO>> join(
            @Parameter(description = "Event UUID") @PathVariable UUID eventId,
            @Valid @RequestBody JoinQueueRequestDTO request,
            @Parameter(description = "Optional: the queueToken you were given, to get your place back")
            @RequestHeader(value = "X-Queue-Token", required = false) String queueToken) {
        String phone = MsisdnValidator.normalizeToE164(request.phoneNumber(), deploymentCountry)
                .orElseThrow(() -> new BadRequestException("That phone number doesn't look valid. Please enter "
                        + "it in full international format, e.g. +263772000000."));
        QueueService.Standing standing = queue.join(eventId, phone, queueToken, bookings.liveSalesWindow(eventId));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("You're in the queue", QueueStandingDTO.of(standing)));
    }

    @GetMapping("/{eventId}")
    @Operation(summary = "Check your place in an event's queue",
            description = """
                    Send the queueToken as X-Queue-Token. Ask no more often than pollAfterSeconds. When it is
                    your turn the answer is ADMITTED with an admissionPass: book with POST /bookings, the
                    header X-Admission-Pass and the same phone number, before passExpiresAt. The pass may be
                    used again until then (to retry a booking). After it, PASS_EXPIRED: join again. A place is
                    kept for at least 30 minutes after its turn came; then it is 404 NOT_IN_QUEUE, and joining
                    again gives a new one.
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Your place", content = @Content(examples = {
                    @ExampleObject(name = "Waiting", value = """
                            {"code":"200 OK","message":"Queue status","data":{
                              "status":"WAITING","position":214,"estimatedWaitSeconds":43,"pollAfterSeconds":5}}
                            """),
                    @ExampleObject(name = "Your turn", value = """
                            {"code":"200 OK","message":"Queue status","data":{
                              "status":"ADMITTED","admissionPass":"9c8b7a6f5e4d3c2b1a09f8e7d6c5b4a3",
                              "passExpiresAt":"2026-12-10T09:42:00+02:00"}}
                            """)})),
            @ApiResponse(responseCode = "404", description = "Not in the queue", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"You're not in the queue for this event. Join it again.",
                     "data":{"errorCode":"NOT_IN_QUEUE"}}
                    """))),
            @ApiResponse(responseCode = "503", description = "Not answering", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"503 SERVICE_UNAVAILABLE","message":"The queue isn't answering just now. Please try again in a moment.",
                     "data":{"errorCode":"QUEUE_UNAVAILABLE"}}
                    """)))
    })
    public ResponseEntity<ApiResult<QueueStandingDTO>> status(
            @Parameter(description = "Event UUID") @PathVariable UUID eventId,
            @Parameter(description = "The queueToken you were given when you joined")
            @RequestHeader(value = "X-Queue-Token", required = false) String queueToken) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Queue status", QueueStandingDTO.of(queue.status(eventId, queueToken))));
    }
}
