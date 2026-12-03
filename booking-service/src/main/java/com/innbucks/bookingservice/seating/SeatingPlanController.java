package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.exception.NotFoundException;
import com.innbucks.bookingservice.security.AuthenticatedCaller;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * An event's seating plan (TIC-36): read it, check one, save one, and put a
 * series template's plan on its dates. Off ({@code bookings.seating.enabled=false})
 * every endpoint is a 404.
 */
@RestController
@RequestMapping("/seating-plans")
@Tag(name = "Seating plans", description = "Which ticket types sell where on an approved seating map")
public class SeatingPlanController {

    static final String READERS = "hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER','PRODUCT_OFFICER')";
    static final String WRITERS = "hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER')";

    private final SeatingPlanEndpoints endpoints;
    private final SeatingPublicView publicView;
    private final boolean enabled;

    public SeatingPlanController(SeatingPlanEndpoints endpoints, SeatingPublicView publicView,
                                 @Value("${bookings.seating.enabled:true}") boolean enabled) {
        this.endpoints = endpoints;
        this.publicView = publicView;
        this.enabled = enabled;
    }

    @GetMapping("/events/{eventId}/public")
    @io.swagger.v3.oas.annotations.security.SecurityRequirements()
    @Operation(summary = "An event's seating plan, as buyers see it (no sign-in)",
            description = "Which ticket type sells where, and the approved map version (read the map at mapPath: "
                    + "public, never changes). Only a PUBLISHED plan on a published event; anything else is the "
                    + "same 404. Cached for a minute.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    SeatingPlanExamples.PUBLIC_PLAN_200))),
            @ApiResponse(responseCode = "404", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.PUBLIC_404))),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.PUBLIC_503)))
    })
    public ResponseEntity<ApiResult<SeatingPublicView.PublicPlan>> publicPlan(@PathVariable UUID eventId) {
        return ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl
                        .maxAge(java.time.Duration.ofSeconds(60)).cachePublic())
                .body(ApiResult.ok("Seating plan retrieved", publicView.plan(eventId)));
    }

    @GetMapping("/events/{eventId}/availability")
    @io.swagger.v3.oas.annotations.security.SecurityRequirements()
    @Operation(summary = "What is left on an event's seating plan (no sign-in)",
            description = "Per block: a level (AVAILABLE, FEW_LEFT, SOLD_OUT, NOT_ON_SALE), the ticket type's "
                    + "current price, and for blocks sold by seat the seats taken (held, sold, unavailable); every "
                    + "other seat of the block is free. Blocks sold by count get a level only. Cached for "
                    + SeatingPublicView.CACHE_SECONDS + " seconds; poll no more often than pollSeconds.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    SeatingPlanExamples.AVAILABILITY_200))),
            @ApiResponse(responseCode = "404", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.PUBLIC_404))),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.PUBLIC_503)))
    })
    public ResponseEntity<ApiResult<SeatingPublicView.Availability>> availability(@PathVariable UUID eventId) {
        return ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl
                        .maxAge(java.time.Duration.ofSeconds(SeatingPublicView.CACHE_SECONDS)).cachePublic())
                .body(ApiResult.ok("Seating availability retrieved", publicView.availability(eventId)));
    }

    @GetMapping("/events/{eventId}")
    @PreAuthorize(READERS)
    @Operation(summary = "An event's seating plan",
            description = "The plan with its revision (send it back to change the plan) and, per block, how many "
                    + "places are held, sold or kept off sale. The event's organizer, or InnBucks staff.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    "{\"code\":\"200 OK\",\"message\":\"Seating plan retrieved\",\"data\":"
                            + SeatingPlanExamples.PLAN + "}"))),
            @ApiResponse(responseCode = "404", content = @Content(examples = {
                    @ExampleObject(name = "No plan", value = SeatingPlanExamples.PLAN_404),
                    @ExampleObject(name = "Not your event, or unknown", value = SeatingPlanExamples.EVENT_404)})),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.UNAVAILABLE_503)))
    })
    public ResponseEntity<ApiResult<SeatingPlanDtos.PlanView>> get(@PathVariable UUID eventId,
                                                                   Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Seating plan retrieved",
                endpoints.get(eventId, caller(authentication))));
    }

    @PostMapping("/events/{eventId}/check")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Check a seating plan without saving it",
            description = "The same checks as a save against the map, the event's ticket types and its capacity; "
                    + "every problem at once, keyed by place. The rules about places already taken are checked "
                    + "only on save.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.CHECK))),
            @ApiResponse(responseCode = "400", content = @Content(examples = {
                    @ExampleObject(name = "Doesn't fit", value = SeatingPlanExamples.INVALID_400),
                    @ExampleObject(name = "Version not approved", value = SeatingPlanExamples.NOT_APPROVED_400)})),
            @ApiResponse(responseCode = "404", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.EVENT_404))),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.UNAVAILABLE_503)))
    })
    public ResponseEntity<ApiResult<SeatingPlanDtos.CheckView>> check(
            @PathVariable UUID eventId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.SAVE_BODY)))
            @RequestBody SeatingPlanDtos.PlanBody body,
            Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("The plan fits the map",
                endpoints.check(eventId, body, caller(authentication))));
    }

    @PutMapping("/events/{eventId}")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Save an event's seating plan",
            description = "A first plan has no revision; a change sends the revision it loaded. A kept block is "
                    + "sent with its id; a block left out is removed. A block with places held, sold or kept off "
                    + "sale keeps its ticket type, sell mode, section and those places, and is never removed. An "
                    + "event with bookings made without a seat can't get a plan.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    "{\"code\":\"200 OK\",\"message\":\"Seating plan saved\",\"data\":"
                            + SeatingPlanExamples.PLAN + "}"))),
            @ApiResponse(responseCode = "400", content = @Content(examples = {
                    @ExampleObject(name = "Doesn't fit", value = SeatingPlanExamples.INVALID_400),
                    @ExampleObject(name = "Places taken", value = SeatingPlanExamples.TAKEN_400),
                    @ExampleObject(name = "Version not approved", value = SeatingPlanExamples.NOT_APPROVED_400)})),
            @ApiResponse(responseCode = "404", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.EVENT_404))),
            @ApiResponse(responseCode = "409", content = @Content(examples = {
                    @ExampleObject(name = "Changed meanwhile", value = SeatingPlanExamples.CHANGED_409),
                    @ExampleObject(name = "Has bookings", value = SeatingPlanExamples.HAS_BOOKINGS_409)})),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.UNAVAILABLE_503)))
    })
    public ResponseEntity<ApiResult<SeatingPlanDtos.PlanView>> save(
            @PathVariable UUID eventId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.SAVE_BODY)))
            @RequestBody SeatingPlanDtos.PlanBody body,
            Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Seating plan saved",
                endpoints.save(eventId, body, caller(authentication))));
    }

    @PostMapping("/events/{templateEventId}/apply-to-dates")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Put a series template's plan on its dates",
            description = "Each date gets the template's plan with its own ticket types (matched by name): "
                    + "COPIED (it had none) or UPDATED (it had the template's, unchanged, with nothing taken). A "
                    + "date whose plan someone changed is KEPT_OWN, one with places held or sold KEPT_SOLD, one "
                    + "missing a ticket type TICKET_TYPES_DIFFER.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.APPLY))),
            @ApiResponse(responseCode = "404", content = @Content(examples = {
                    @ExampleObject(name = "No plan", value = SeatingPlanExamples.PLAN_404),
                    @ExampleObject(name = "Not your event", value = SeatingPlanExamples.EVENT_404)})),
            @ApiResponse(responseCode = "409", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.NOT_TEMPLATE_409))),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.UNAVAILABLE_503)))
    })
    public ResponseEntity<ApiResult<SeatingPlanDtos.ApplyView>> applyToDates(@PathVariable UUID templateEventId,
                                                                            Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Seating plan applied to the series' dates",
                endpoints.applyToDates(templateEventId, caller(authentication))));
    }

    @PostMapping("/events/{eventId}/publish")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Publish an event's seating plan",
            description = "Buyers see and book only a published plan (TIC-37). Publishing checks the plan again "
                    + "against the event as it is now: every block's ticket type still exists, every ticket type "
                    + "has places on the map, and the plan sells no more than the event's capacity. Already "
                    + "published = no change. Body optional: on a series template, {\"dates\":true} also "
                    + "publishes each date's plan, answering per date (PUBLISHED, ALREADY_PUBLISHED, NOT_READY, "
                    + "NO_PLAN); dates made later from a published template come out published. To stop selling "
                    + "for a while, pause the EVENT's sales (POST /events/{id}/pause-sales).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.PUBLISHED))),
            @ApiResponse(responseCode = "400", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.NOT_READY_400))),
            @ApiResponse(responseCode = "404", content = @Content(examples = {
                    @ExampleObject(name = "No plan", value = SeatingPlanExamples.PLAN_404),
                    @ExampleObject(name = "Not your event", value = SeatingPlanExamples.EVENT_404)})),
            @ApiResponse(responseCode = "409", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.NOT_TEMPLATE_409))),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.UNAVAILABLE_503)))
    })
    public ResponseEntity<ApiResult<SeatingPlanDtos.PublishView>> publish(
            @PathVariable UUID eventId,
            @RequestBody(required = false) SeatingPlanDtos.PublishBody body,
            Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Seating plan published",
                endpoints.publish(eventId, body, caller(authentication))));
    }

    @PostMapping("/events/{eventId}/unpublish")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Take an event's seating plan back to a draft",
            description = "Only while nothing is held, sold or kept off sale on it (409 PLAN_IN_USE): buyers who "
                    + "hold places keep seeing them. A draft = no change. No body.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    "{\"code\":\"200 OK\",\"message\":\"Seating plan back to draft\",\"data\":"
                            + SeatingPlanExamples.PLAN + "}"))),
            @ApiResponse(responseCode = "404", content = @Content(examples = {
                    @ExampleObject(name = "No plan", value = SeatingPlanExamples.PLAN_404),
                    @ExampleObject(name = "Not your event", value = SeatingPlanExamples.EVENT_404)})),
            @ApiResponse(responseCode = "409", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.IN_USE_409))),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.UNAVAILABLE_503)))
    })
    public ResponseEntity<ApiResult<SeatingPlanDtos.PlanView>> unpublish(@PathVariable UUID eventId,
                                                                        Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Seating plan back to draft",
                endpoints.unpublish(eventId, caller(authentication))));
    }

    // ------------------------------------------------- seats kept off sale (TIC-7)

    @GetMapping("/events/{eventId}/holds")
    @PreAuthorize(READERS)
    @Operation(summary = "The seats kept off sale on an event",
            description = "Every seat or unit kept off sale, with why, who and when. Staff see the account that held "
                    + "it; an organizer sees \"You\" or \"InnBucks\". The event's organizer, or InnBucks staff.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    SeatingPlanExamples.HOLDS_200))),
            @ApiResponse(responseCode = "404", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.EVENT_404))),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.UNAVAILABLE_503)))
    })
    public ResponseEntity<ApiResult<SeatHoldDtos.HoldsView>> holds(@PathVariable UUID eventId,
                                                                   Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Seats kept off sale retrieved",
                endpoints.holds(eventId, caller(authentication))));
    }

    @PostMapping("/events/{eventId}/holds")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Keep seats off sale",
            description = """
                    Seats or units of blocks sold by seat (`N1:A:12`, `VIP:T4`, a bus seat `L:12`, any letter case),
                    on a draft or published plan, with sales or without: the plan and its revision don't change.
                    A kept-off-sale seat is never sold and shows as `unavailable` in the public availability. All or
                    nothing: a seat the plan doesn't sell by seat is 400 SEAT_NOT_ON_PLAN, a seat held for a buyer or
                    sold is 409 SEAT_TAKEN, and nothing is changed. A seat already kept off sale is left as it was
                    (`alreadyHeld`). A reason is required. Every hold is recorded.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    SeatingPlanExamples.HOLD_200))),
            @ApiResponse(responseCode = "400", content = @Content(examples = {
                    @ExampleObject(name = "Not sold by seat", value = SeatingPlanExamples.HOLD_SEAT_NOT_ON_PLAN_400),
                    @ExampleObject(name = "No reason", value = SeatingPlanExamples.HOLD_REASON_400)})),
            @ApiResponse(responseCode = "404", content = @Content(examples = {
                    @ExampleObject(name = "No plan", value = SeatingPlanExamples.PLAN_404),
                    @ExampleObject(name = "Not your event, or unknown", value = SeatingPlanExamples.EVENT_404)})),
            @ApiResponse(responseCode = "409", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.HOLD_SEAT_TAKEN_409))),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.UNAVAILABLE_503)))
    })
    public ResponseEntity<ApiResult<SeatHoldDtos.HoldView>> hold(@PathVariable UUID eventId,
                                                                 @RequestBody(required = false)
                                                                 SeatHoldDtos.HoldBody body,
                                                                 Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Seats kept off sale",
                endpoints.hold(eventId, body, caller(authentication))));
    }

    @PostMapping("/events/{eventId}/holds/release")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Put kept-off-sale seats back on sale",
            description = "Only seats kept off sale are released; a seat that is free, held for a buyer or sold is "
                    + "left as it is and listed in `notHeld`. An optional reason is kept in the record. POST, not "
                    + "DELETE, because the seats travel in the body.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    SeatingPlanExamples.RELEASE_200))),
            @ApiResponse(responseCode = "404", content = @Content(examples = {
                    @ExampleObject(name = "No plan", value = SeatingPlanExamples.PLAN_404),
                    @ExampleObject(name = "Not your event, or unknown", value = SeatingPlanExamples.EVENT_404)})),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.UNAVAILABLE_503)))
    })
    public ResponseEntity<ApiResult<SeatHoldDtos.ReleaseView>> release(@PathVariable UUID eventId,
                                                                       @RequestBody(required = false)
                                                                       SeatHoldDtos.ReleaseBody body,
                                                                       Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Seats back on sale",
                endpoints.release(eventId, body, caller(authentication))));
    }

    @PutMapping("/events/{eventId}/holds/blocks/{blockId}")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Keep a number of a count block's places off sale",
            description = """
                    For a block sold by count (standing, unreserved), which has no seats to name: sets how many of
                    its places are kept off sale. `places` is the new total, so sending it twice changes nothing; 0
                    puts them all back on sale. It must fit beside what is sold and held (409 NOT_ENOUGH_PLACES,
                    `data.mostYouCanKeep`). A reason is required above 0. The plan and its revision don't change.
                    Recorded in the history as SET.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    SeatingPlanExamples.BLOCK_HOLD_200))),
            @ApiResponse(responseCode = "400", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.HOLD_REASON_400))),
            @ApiResponse(responseCode = "404", content = @Content(examples = {
                    @ExampleObject(name = "No such count block", value = SeatingPlanExamples.BLOCK_NOT_FOUND_404),
                    @ExampleObject(name = "Not your event, or unknown", value = SeatingPlanExamples.EVENT_404)})),
            @ApiResponse(responseCode = "409", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.BLOCK_HOLD_NOT_ENOUGH_409)))
    })
    public ResponseEntity<ApiResult<SeatHoldDtos.BlockHoldView>> setBlockHold(
            @PathVariable UUID eventId, @PathVariable UUID blockId,
            @RequestBody(required = false) SeatHoldDtos.BlockHoldBody body, Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Places kept off sale",
                endpoints.setBlockHold(eventId, blockId, body, caller(authentication))));
    }

    @GetMapping("/events/{eventId}/holds/history")
    @PreAuthorize(READERS)
    @Operation(summary = "Who kept which seats off sale, and when",
            description = "The latest 200 holds and releases on the event, newest first. Never changed or deleted.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value =
                    SeatingPlanExamples.HOLD_HISTORY_200))),
            @ApiResponse(responseCode = "404", content = @Content(examples = @ExampleObject(
                    value = SeatingPlanExamples.EVENT_404)))
    })
    public ResponseEntity<ApiResult<java.util.List<SeatHoldDtos.HistoryEntry>>> holdHistory(
            @PathVariable UUID eventId, Authentication authentication) {
        requireEnabled();
        return ResponseEntity.ok(ApiResult.ok("Seat holds history retrieved",
                endpoints.holdHistory(eventId, caller(authentication))));
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new NotFoundException("Not found");
        }
    }

    static SeatingPlanEndpoints.Caller caller(Authentication authentication) {
        UUID organizer = AuthenticatedCaller.organizerUuid(authentication);
        String actor = organizer != null ? organizer.toString() : authentication.getName();
        return new SeatingPlanEndpoints.Caller(organizer, AuthenticatedCaller.isPlatformStaff(authentication),
                actor);
    }
}
