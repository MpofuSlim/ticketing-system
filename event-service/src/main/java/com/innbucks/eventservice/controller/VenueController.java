package com.innbucks.eventservice.controller;

import com.innbucks.eventservice.dto.ApiResult;
import com.innbucks.eventservice.dto.seating.VenueDTO;
import com.innbucks.eventservice.dto.seating.VenueRequestDTO;
import com.innbucks.eventservice.service.SeatingCaller;
import com.innbucks.eventservice.service.VenueService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Venues (TIC-33): an organizer's own, and InnBucks' shared catalogue. See {@link VenueService}. */
@RestController
@RequestMapping("/venues")
@Validated
@RequiredArgsConstructor
@Tag(name = "Seating: venues", description = "Places events happen. An organizer's own venues and InnBucks' "
        + "shared catalogue. Layouts (how a venue is set out) are under /seating-layouts.")
public class VenueController {

    static final String READERS = "hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_OFFICER','PRODUCT_MANAGER')";
    static final String WRITERS = "hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER')";

    private final VenueService venues;

    @PostMapping
    @PreAuthorize(WRITERS)
    @Operation(summary = "Create a venue",
            description = "An organizer creates its own venue. SUPER_ADMIN and PRODUCT_MANAGER create one in "
                    + "InnBucks' shared catalogue, which every organizer can see and add layouts to.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Created", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"201 CREATED\",\"message\":\"Venue created\",\"data\":"
                    + SeatingExamples.MY_VENUE + "}"))),
            @ApiResponse(responseCode = "400", description = "A field is wrong", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"Validation failed",
                     "data":{"longitude":"Send the latitude and the longitude together, or neither."}}"""))),
            @ApiResponse(responseCode = "403", description = "Not an organizer or InnBucks staff",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.ROLE_403)))
    })
    public ResponseEntity<ApiResult<VenueDTO>> create(@Valid @RequestBody VenueRequestDTO request,
                                                      Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Venue created", venues.create(SeatingCaller.of(authentication), request)));
    }

    @GetMapping
    @PreAuthorize(READERS)
    @Operation(summary = "List venues",
            description = "An organizer gets its own venues and InnBucks' shared ones; InnBucks staff get every "
                    + "venue. Sorted by name. `q` searches the name and the city.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "A page of venues", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Venues retrieved\",\"data\":{\"content\":["
                    + SeatingExamples.VENUE + "," + SeatingExamples.MY_VENUE
                    + "],\"totalElements\":2,\"totalPages\":1,\"number\":0,\"size\":20}}")))
    })
    public ResponseEntity<ApiResult<Page<VenueDTO>>> list(
            @Parameter(description = "Search the name and city") @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Venues retrieved",
                venues.list(SeatingCaller.of(authentication), q, page, size)));
    }

    @GetMapping("/{venueId}")
    @PreAuthorize(READERS)
    @Operation(summary = "One venue")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The venue", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Venue retrieved\",\"data\":"
                    + SeatingExamples.VENUE + "}"))),
            @ApiResponse(responseCode = "404", description = "Unknown, deleted or another organizer's",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.VENUE_404)))
    })
    public ResponseEntity<ApiResult<VenueDTO>> get(@PathVariable UUID venueId, Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Venue retrieved",
                venues.get(SeatingCaller.of(authentication), venueId)));
    }

    @PutMapping("/{venueId}")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Change a venue",
            description = "Replaces every field. An organizer changes only its own venues; a shared venue is "
                    + "changed by SUPER_ADMIN or PRODUCT_MANAGER.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Changed", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Venue updated\",\"data\":"
                    + SeatingExamples.MY_VENUE + "}"))),
            @ApiResponse(responseCode = "403", description = "A shared venue, changed by an organizer",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.SHARED_VENUE_403))),
            @ApiResponse(responseCode = "404", description = "Unknown, deleted or another organizer's",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.VENUE_404)))
    })
    public ResponseEntity<ApiResult<VenueDTO>> update(@PathVariable UUID venueId,
                                                      @Valid @RequestBody VenueRequestDTO request,
                                                      Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Venue updated",
                venues.update(SeatingCaller.of(authentication), venueId, request)));
    }

    @DeleteMapping("/{venueId}")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Delete a venue", description = "Only once it has no layouts left.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Deleted", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Venue deleted\",\"data\":null}"))),
            @ApiResponse(responseCode = "403", description = "A shared venue, deleted by an organizer",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.SHARED_VENUE_403))),
            @ApiResponse(responseCode = "404", description = "Unknown, deleted or another organizer's",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.VENUE_404))),
            @ApiResponse(responseCode = "409", description = "It still has layouts", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"409 CONFLICT","message":"This venue still has layouts. Delete them first.",
                     "data":{"errorCode":"VENUE_IN_USE","layouts":2}}""")))
    })
    public ResponseEntity<ApiResult<Void>> delete(@PathVariable UUID venueId, Authentication authentication) {
        venues.delete(SeatingCaller.of(authentication), venueId);
        return ResponseEntity.ok(ApiResult.ok("Venue deleted", null));
    }
}
