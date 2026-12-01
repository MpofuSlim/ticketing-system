package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.exception.BadRequestException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * event-service's calls about seating plans (TIC-36), internal only: the
 * X-Internal-Token here, the {@code /bookings/internal/**} permitAll in
 * SecurityConfig, and the gateway's booking-internal-deny. Not behind the
 * seating switch: an existing plan must keep answering for capacity checks
 * and series dates.
 */
@RestController
@RequestMapping("/bookings/internal/seating-plans")
@Slf4j
public class SeatingPlanInternalController {

    /** At most this many event ids per published-maps call: they ride the query string. */
    static final int MAX_EVENT_IDS = 100;

    private final SeatingPlanService service;
    private final SeatingPlanRepository plans;
    private final String expectedInternalToken;
    private final boolean seatingEnabled;

    public SeatingPlanInternalController(SeatingPlanService service, SeatingPlanRepository plans,
                                         @Value("${innbucks.internal-api-token:}") String expectedInternalToken,
                                         @Value("${bookings.seating.enabled:true}") boolean seatingEnabled) {
        this.service = service;
        this.plans = plans;
        this.expectedInternalToken = expectedInternalToken;
        this.seatingEnabled = seatingEnabled;
    }

    @GetMapping("/published")
    @SecurityRequirements()
    @Operation(summary = "Which events have a published seating plan (internal)",
            description = "event-service asks for the events of a list page or an event page, to set "
                    + "`seatingMap` on them (TIC-45). Lists only events whose plan is PUBLISHED, with the approved "
                    + "map version; an event with none is absent. Empty when seat sales are switched off, as the "
                    + "public seat map is then a 404. At most 100 ids.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value = """
                    {"code":"200 OK","message":"Published seating plans",
                     "data":[{"eventId":"3fa85f64-5717-4562-b3fc-2c963f66afa6",
                              "layoutVersionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d"}]}"""))),
            @ApiResponse(responseCode = "400", content = @Content(examples = @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"At most 100 eventIds per call","data":null}"""))),
            @ApiResponse(responseCode = "401", content = @Content(examples = @ExampleObject(value = """
                    {"code":"401 UNAUTHORIZED","message":"Missing or invalid X-Internal-Token","data":null}""")))
    })
    public ResponseEntity<ApiResult<java.util.List<SeatingPlanDtos.PublishedMap>>> published(
            @org.springframework.web.bind.annotation.RequestParam(name = "eventIds", required = false)
            java.util.List<UUID> eventIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        if (!authorizedInternal(internalToken)) {
            return unauthorized();
        }
        java.util.Set<UUID> ids = new java.util.LinkedHashSet<>();
        if (eventIds != null) {
            eventIds.stream().filter(java.util.Objects::nonNull).forEach(ids::add);
        }
        if (ids.size() > MAX_EVENT_IDS) {
            throw new BadRequestException("At most " + MAX_EVENT_IDS + " eventIds per call");
        }
        java.util.List<SeatingPlanDtos.PublishedMap> out = !seatingEnabled || ids.isEmpty() ? java.util.List.of()
                : plans.findByEventIdIn(ids).stream()
                        .filter(p -> p.getStatus() == SeatingPlanStatus.PUBLISHED)
                        .map(p -> new SeatingPlanDtos.PublishedMap(p.getEventId(), p.getLayoutVersionId()))
                        .toList();
        return ResponseEntity.ok(ApiResult.ok("Published seating plans", out));
    }

    @GetMapping("/{eventId}/places")
    @SecurityRequirements()
    @Operation(summary = "How many places an event's plan sells (internal)",
            description = "event-service asks before lowering an event's capacity. Always 200: hasPlan false when "
                    + "the event has none.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value = """
                    {"code":"200 OK","message":"Seating plan places",
                     "data":{"eventId":"3fa85f64-5717-4562-b3fc-2c963f66afa6","hasPlan":true,"places":315}}"""))),
            @ApiResponse(responseCode = "401", content = @Content(examples = @ExampleObject(value = """
                    {"code":"401 UNAUTHORIZED","message":"Missing or invalid X-Internal-Token","data":null}""")))
    })
    public ResponseEntity<ApiResult<SeatingPlanDtos.PlacesView>> places(
            @PathVariable UUID eventId,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        if (!authorizedInternal(internalToken)) {
            return unauthorized();
        }
        Integer places = service.totalPlaces(eventId).orElse(null);
        return ResponseEntity.ok(ApiResult.ok("Seating plan places",
                new SeatingPlanDtos.PlacesView(eventId, places != null, places)));
    }

    @PostMapping("/copy")
    @SecurityRequirements()
    @Operation(summary = "Copy a series template's plan onto a new date (internal)",
            description = "The series generator calls it after copying the template's ticket types; "
                    + "categoryIds maps each template ticket type to the date's. Safe to repeat.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value = """
                    {"code":"200 OK","message":"Seating plan copy","data":{"outcome":"COPIED"}}"""))),
            @ApiResponse(responseCode = "401", content = @Content(examples = @ExampleObject(value = """
                    {"code":"401 UNAUTHORIZED","message":"Missing or invalid X-Internal-Token","data":null}""")))
    })
    public ResponseEntity<ApiResult<SeatingPlanDtos.CopyView>> copy(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody SeatingPlanDtos.CopyBody body) {
        if (!authorizedInternal(internalToken)) {
            return unauthorized();
        }
        if (body == null || body.templateEventId() == null || body.dateEventId() == null) {
            throw new BadRequestException("templateEventId and dateEventId are required");
        }
        SeatingPlanService.CopyOutcome outcome = service.copyFromTemplate(body.templateEventId(),
                body.dateEventId(), body.categoryIds(), "series-generator");
        return ResponseEntity.ok(ApiResult.ok("Seating plan copy", new SeatingPlanDtos.CopyView(outcome)));
    }

    private static <T> ResponseEntity<ApiResult<T>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Missing or invalid X-Internal-Token"));
    }

    private boolean authorizedInternal(String presented) {
        if (expectedInternalToken == null || expectedInternalToken.isBlank() || presented == null) {
            return false;
        }
        return MessageDigest.isEqual(expectedInternalToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}
