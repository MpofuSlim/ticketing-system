package com.innbucks.eventservice.controller;

import com.innbucks.eventservice.dto.ApiResult;
import com.innbucks.eventservice.dto.FareAgeLimitsDTO;
import com.innbucks.eventservice.dto.SetFareAgeLimitsRequestDTO;
import com.innbucks.eventservice.exception.BadRequestException;
import com.innbucks.eventservice.exception.ForbiddenException;
import com.innbucks.eventservice.security.AuthenticatedCaller;
import com.innbucks.eventservice.service.FareAgeLimitsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * An organizer's age limits for the Child and Infant fares (TIC-75). One
 * setting per organizer, used by every event of theirs; buyers see it on the
 * event page as {@code fareAgeLimits}. Not checked at booking.
 */
@RestController
@RequestMapping("/event-organizer/fare-age-limits")
@RequiredArgsConstructor
@Tag(name = "Fare age limits", description = "Who counts as a child or an infant on a lap for an organizer's "
        + "Child and Infant fares.")
@SecurityRequirement(name = "bearerAuth")
public class FareAgeLimitsController {

    private static final String READERS =
            "hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_OFFICER','PRODUCT_MANAGER')";
    /** The organizer, or InnBucks staff acting for one; never the read-only PRODUCT_OFFICER. */
    private static final String WRITERS = "hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER')";

    private static final String STAFF_PARAM = "InnBucks staff only: the organizer. Required for staff; an "
            + "organizer leaves it out (naming another organizer is 403).";

    private static final String SET_EXAMPLE = """
            { "code": "200 OK", "message": "Fare age limits saved", "data": {
              "organizerUuid": "8f14e45f-ceea-467a-9b0e-1c2d3e4f5a6b",
              "infantMaxAge": 1, "childMinAge": 2, "childMaxAge": 11, "defaults": false,
              "updatedAt": "2026-12-02T10:15:00+02:00" } }""";
    private static final String DEFAULTS_EXAMPLE = """
            { "code": "200 OK", "message": "Fare age limits retrieved", "data": {
              "organizerUuid": "8f14e45f-ceea-467a-9b0e-1c2d3e4f5a6b",
              "infantMaxAge": 1, "childMinAge": 2, "childMaxAge": 11, "defaults": true } }""";
    private static final String ORDER_EXAMPLE = """
            { "code": "400 BAD_REQUEST", "message": "childMaxAge must be above infantMaxAge: a child is older \
            than an infant on a lap.", "data": null }""";
    private static final String VALIDATION_EXAMPLE = """
            { "code": "400 BAD_REQUEST", "message": "Validation failed",
              "data": { "childMaxAge": "childMaxAge must be 2 to 17" } }""";
    private static final String STAFF_NEEDS_ORGANIZER_EXAMPLE = """
            { "code": "400 BAD_REQUEST", "message": "Name the organizer: organizerUuid is required.", "data": null }""";
    private static final String FORBIDDEN_EXAMPLE = """
            { "code": "403 FORBIDDEN", "message": "You can only change your own fare age limits.", "data": null }""";
    private static final String NOT_FOUND_EXAMPLE = """
            { "code": "404 NOT_FOUND", "message": "Organizer not found", "data": null }""";

    private final FareAgeLimitsService service;

    @GetMapping
    @PreAuthorize(READERS)
    @Operation(summary = "Read an organizer's fare age limits",
            description = "Infant on a lap: aged 0 to `infantMaxAge`. Child: `childMinAge` to `childMaxAge`. "
                    + "`defaults: true` while the organizer has not set their own (infant under 2, child 2 to "
                    + "11). Staff name the organizer with `organizerUuid`.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The limits",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Set by the organizer", value = SET_EXAMPLE),
                            @ExampleObject(name = "Defaults", value = DEFAULTS_EXAMPLE)})),
            @ApiResponse(responseCode = "400", description = "Staff without organizerUuid",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = STAFF_NEEDS_ORGANIZER_EXAMPLE))),
            @ApiResponse(responseCode = "403", description = "Another organizer's",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    })
    public ResponseEntity<ApiResult<FareAgeLimitsDTO>> get(
            @Parameter(description = STAFF_PARAM) @RequestParam(required = false) UUID organizerUuid,
            Authentication authentication) {
        Target target = target(authentication, organizerUuid, true);
        return ResponseEntity.ok(ApiResult.ok("Fare age limits retrieved",
                service.get(target.organizer(), target.staff())));
    }

    @PutMapping
    @PreAuthorize(WRITERS)
    @Operation(summary = "Set an organizer's fare age limits",
            description = "Used by every event of the organizer that offers a Child or Infant fare. Shown to "
                    + "buyers, not checked at booking. Both fields are required: `infantMaxAge` 0 to 4, "
                    + "`childMaxAge` 2 to 17 and above `infantMaxAge`. InnBucks staff (SUPER_ADMIN, "
                    + "PRODUCT_MANAGER) may set them for an organizer that owns an event.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Saved",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = SET_EXAMPLE))),
            @ApiResponse(responseCode = "400", description = "Out of range, in the wrong order, or staff without "
                    + "organizerUuid",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Out of range", value = VALIDATION_EXAMPLE),
                            @ExampleObject(name = "Child not above infant", value = ORDER_EXAMPLE),
                            @ExampleObject(name = "Staff without organizer", value = STAFF_NEEDS_ORGANIZER_EXAMPLE)})),
            @ApiResponse(responseCode = "403", description = "Another organizer's",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = FORBIDDEN_EXAMPLE))),
            @ApiResponse(responseCode = "404", description = "Staff naming an organizer with no events",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    })
    public ResponseEntity<ApiResult<FareAgeLimitsDTO>> set(
            @Parameter(description = STAFF_PARAM) @RequestParam(required = false) UUID organizerUuid,
            @Valid @RequestBody SetFareAgeLimitsRequestDTO request,
            Authentication authentication) {
        Target target = target(authentication, organizerUuid, false);
        return ResponseEntity.ok(ApiResult.ok("Fare age limits saved",
                service.set(target.organizer(), request, authentication.getName(), target.staff())));
    }

    @DeleteMapping
    @PreAuthorize(WRITERS)
    @Operation(summary = "Go back to the default fare age limits",
            description = "Removes the organizer's own limits; infant under 2, child 2 to 11 apply again.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Defaults apply",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = DEFAULTS_EXAMPLE))),
            @ApiResponse(responseCode = "400", description = "Staff without organizerUuid",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = STAFF_NEEDS_ORGANIZER_EXAMPLE))),
            @ApiResponse(responseCode = "403", description = "Another organizer's",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    })
    public ResponseEntity<ApiResult<FareAgeLimitsDTO>> reset(
            @Parameter(description = STAFF_PARAM) @RequestParam(required = false) UUID organizerUuid,
            Authentication authentication) {
        Target target = target(authentication, organizerUuid, false);
        return ResponseEntity.ok(ApiResult.ok("Fare age limits reset",
                service.reset(target.organizer(), target.staff())));
    }

    private record Target(UUID organizer, boolean staff) {}

    /**
     * An organizer acts on their own limits (naming another is 403). Staff
     * must name the organizer. A reader that is staff may read; only
     * SUPER_ADMIN and PRODUCT_MANAGER reach a write (the annotation).
     */
    private static Target target(Authentication authentication, UUID named, boolean read) {
        boolean staff = read
                ? AuthenticatedCaller.isPlatformStaff(authentication)
                : hasRole(authentication, "ROLE_SUPER_ADMIN") || hasRole(authentication, "ROLE_PRODUCT_MANAGER");
        if (hasRole(authentication, "ROLE_EVENT_ORGANIZER")) {
            UUID own = AuthenticatedCaller.organizerUuid(authentication);
            if (own == null) own = AuthenticatedCaller.userUuid(authentication);
            if (own == null) throw new ForbiddenException("Your session has no organizer. Please sign in again.");
            if (named == null || named.equals(own)) return new Target(own, false);
            if (!staff) throw new ForbiddenException("You can only change your own fare age limits.");
        }
        if (named == null) throw new BadRequestException("Name the organizer: organizerUuid is required.");
        return new Target(named, true);
    }

    private static boolean hasRole(Authentication authentication, String authority) {
        return authentication.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
