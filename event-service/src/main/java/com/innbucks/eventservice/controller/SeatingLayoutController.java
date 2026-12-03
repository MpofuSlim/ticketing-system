package com.innbucks.eventservice.controller;

import com.innbucks.eventservice.dto.ApiResult;
import com.innbucks.eventservice.entity.SeatingLayout;
import com.innbucks.eventservice.dto.seating.CopyLayoutRequestDTO;
import com.innbucks.eventservice.dto.seating.CreateLayoutRequestDTO;
import com.innbucks.eventservice.dto.seating.LayoutCheckDTO;
import com.innbucks.eventservice.dto.seating.LayoutContentRequestDTO;
import com.innbucks.eventservice.dto.seating.LayoutDTO;
import com.innbucks.eventservice.dto.seating.LayoutVersionDTO;
import com.innbucks.eventservice.dto.seating.RejectVersionRequestDTO;
import com.innbucks.eventservice.dto.seating.RenameLayoutRequestDTO;
import com.innbucks.eventservice.dto.seating.ReviewQueueItemDTO;
import com.innbucks.eventservice.dto.seating.SaveDraftRequestDTO;
import com.innbucks.eventservice.dto.seating.SubmitVersionRequestDTO;
import com.innbucks.eventservice.service.SeatingCaller;
import com.innbucks.eventservice.seating.LayoutImages;
import com.innbucks.eventservice.service.SeatingLayoutImageService;
import com.innbucks.eventservice.service.SeatingLayoutReviewService;
import com.innbucks.eventservice.service.SeatingLayoutService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.util.UUID;

/** Seating layouts and their versions (TIC-33, TIC-35). See {@link SeatingLayoutService}. */
@RestController
@RequestMapping("/seating-layouts")
@Validated
@RequiredArgsConstructor
@Tag(name = "Seating: layouts", description = "How a venue is set out: sections, rows, seats, tables and gates. "
        + "A layout has numbered versions; only a DRAFT changes, and an APPROVED version never does.")
public class SeatingLayoutController {

    private static final String READERS = VenueController.READERS;
    private static final String WRITERS = VenueController.WRITERS;
    /** Who decides a review (TIC-12): never PRODUCT_OFFICER (read-only), never an organizer. */
    private static final String REVIEWERS = "hasAnyRole('SUPER_ADMIN','PRODUCT_MANAGER')";
    /** Who reads the review queue. */
    private static final String STAFF_READERS = "hasAnyRole('SUPER_ADMIN','PRODUCT_OFFICER','PRODUCT_MANAGER')";
    private static final String MAP_400 = "Every problem with the map, keyed by its place";

    private final SeatingLayoutService layouts;
    private final SeatingLayoutReviewService review;
    private final SeatingLayoutImageService images;

    @PostMapping
    @PreAuthorize(WRITERS)
    @Operation(summary = "Create a layout with its first draft",
            description = """
                    A new layout on a venue the caller can see, with version 1 as a DRAFT holding `content`.
                    An organizer's layout is its own, on its own venue or a shared one. A layout created by
                    SUPER_ADMIN or PRODUCT_MANAGER joins InnBucks' shared catalogue and must be on a shared venue.

                    `kind: VEHICLE` (TIC-74) is a bus's seat grid: no `venueId`, and `content.vehicle` holds one
                    deck (`L`) or two (`L` and `U`), each a grid of up to 30 rows by 7 columns, with the cells that
                    are a seat, the driver, a door, stairs, a toilet or luggage. Every seat carries the number the
                    operator typed (1 to 4 letters or digits, unique in the vehicle ignoring case); its key is
                    `L:12`. At most 120 seats.

                    The map is checked in full: every problem comes back at once, keyed by its place in the body
                    (`content.sections[0].rows[1].seatTo`). A field the map does not have is refused, never
                    dropped. Body at most 5 MB.""")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Created", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"201 CREATED\",\"message\":\"Layout created\",\"data\":"
                    + SeatingExamples.LAYOUT + "}"))),
            @ApiResponse(responseCode = "400", description = MAP_400, content = @Content(examples = {
                    @ExampleObject(name = "Map", value = SeatingExamples.VALIDATION_400),
                    @ExampleObject(name = "Vehicle", value = """
                            {"code":"400 BAD_REQUEST","message":"Validation failed",
                             "data":{"content.vehicle.decks[0].cells[3].number":"Another seat already has number 2.",
                                     "content.vehicle.decks[0].cells[7].col":"The column must be between 1 and the deck's number of columns."}}"""),
                    @ExampleObject(name = "Vehicle with a venue", value = """
                            {"code":"400 BAD_REQUEST","message":"Validation failed",
                             "data":{"venueId":"A vehicle layout belongs to no venue. Leave it out."}}"""),
                    @ExampleObject(name = "Venue", value = """
                            {"code":"400 BAD_REQUEST","message":"Validation failed",
                             "data":{"venueId":"Venue not found."}}""")})),
            @ApiResponse(responseCode = "413", description = "Body over 5 MB", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"413 PAYLOAD_TOO_LARGE","message":"The map is too large. Send at most 5 MB.","data":null}""")))
    })
    public ResponseEntity<ApiResult<LayoutDTO>> create(@Valid @RequestBody CreateLayoutRequestDTO request,
                                                       Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.created("Layout created",
                layouts.create(SeatingCaller.of(authentication), request)));
    }

    @PostMapping("/copy")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Copy a version into a new layout of your own",
            description = """
                    Copies a version the caller can see (one of its own, or an APPROVED version of InnBucks'
                    shared catalogue) into a new layout owned by the caller, as version 1, a DRAFT.
                    `copiedFromVersionId` records where it came from. `venueId` defaults to the source's venue; a
                    VEHICLE layout's copy has no venue, so leave `venueId` out.""")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Copied", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"201 CREATED\",\"message\":\"Layout copied\",\"data\":"
                    + SeatingExamples.LAYOUT + "}"))),
            @ApiResponse(responseCode = "404", description = "A version the caller can't see",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.VERSION_404)))
    })
    public ResponseEntity<ApiResult<LayoutDTO>> copy(@Valid @RequestBody CopyLayoutRequestDTO request,
                                                     Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.created("Layout copied",
                layouts.copy(SeatingCaller.of(authentication), request)));
    }

    @PostMapping("/validate")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Check a map without saving it",
            description = "The same checks as a save. 200 with the map's counts, or one 400 with every problem.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "A valid map", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"200 OK","message":"The map is valid","data":{"sectionCount":2,"seatCount":40,
                     "unitCount":0,"standingCapacity":500,"totalCapacity":540}}"""))),
            @ApiResponse(responseCode = "400", description = MAP_400, content = @Content(examples =
            @ExampleObject(value = SeatingExamples.VALIDATION_400)))
    })
    public ResponseEntity<ApiResult<LayoutCheckDTO>> validate(@RequestBody LayoutContentRequestDTO request) {
        return ResponseEntity.ok(ApiResult.ok("The map is valid", layouts.check(request.getContent())));
    }

    @GetMapping
    @PreAuthorize(READERS)
    @Operation(summary = "List layouts",
            description = """
                    An organizer gets its own layouts and InnBucks' shared ones; staff get every layout. Each
                    carries its newest approved version and its open draft, without the map. On a shared
                    layout an organizer sees approved versions only. Filter by `venueId` and by `kind`
                    (`VENUE` or `VEHICLE`).""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "A page of layouts", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Layouts retrieved\",\"data\":{\"content\":["
                    + SeatingExamples.LAYOUT_IN_LIST + "],\"totalElements\":1,\"totalPages\":1,\"number\":0,"
                    + "\"size\":20}}")))
    })
    public ResponseEntity<ApiResult<Page<LayoutDTO>>> list(
            @RequestParam(required = false) UUID venueId,
            @RequestParam(required = false) SeatingLayout.Kind kind,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Layouts retrieved",
                layouts.list(SeatingCaller.of(authentication), venueId, kind, page, size)));
    }

    @GetMapping("/{layoutId}")
    @PreAuthorize(READERS)
    @Operation(summary = "One layout, with its versions (no maps)")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The layout", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Layout retrieved\",\"data\":"
                    + SeatingExamples.LAYOUT + "}"))),
            @ApiResponse(responseCode = "404", description = "Unknown, deleted or another organizer's",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.LAYOUT_404)))
    })
    public ResponseEntity<ApiResult<LayoutDTO>> get(@PathVariable UUID layoutId, Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Layout retrieved",
                layouts.get(SeatingCaller.of(authentication), layoutId)));
    }

    @PatchMapping("/{layoutId}")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Rename a layout")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Renamed", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Layout renamed\",\"data\":"
                    + SeatingExamples.LAYOUT + "}"))),
            @ApiResponse(responseCode = "403", description = "A shared layout, renamed by an organizer",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.SHARED_LAYOUT_403))),
            @ApiResponse(responseCode = "404", description = "Unknown, deleted or another organizer's",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.LAYOUT_404)))
    })
    public ResponseEntity<ApiResult<LayoutDTO>> rename(@PathVariable UUID layoutId,
                                                       @Valid @RequestBody RenameLayoutRequestDTO request,
                                                       Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Layout renamed",
                layouts.rename(SeatingCaller.of(authentication), layoutId, request.getName())));
    }

    @DeleteMapping("/{layoutId}")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Delete a layout",
            description = "It leaves every list. Its approved versions stay readable by id, so nothing that uses "
                    + "one breaks.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Deleted", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Layout deleted\",\"data\":null}"))),
            @ApiResponse(responseCode = "403", description = "A shared layout, deleted by an organizer",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.SHARED_LAYOUT_403))),
            @ApiResponse(responseCode = "404", description = "Unknown, deleted or another organizer's",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.LAYOUT_404)))
    })
    public ResponseEntity<ApiResult<Void>> delete(@PathVariable UUID layoutId, Authentication authentication) {
        layouts.delete(SeatingCaller.of(authentication), layoutId);
        return ResponseEntity.ok(ApiResult.ok("Layout deleted", null));
    }

    @PostMapping("/{layoutId}/versions")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Start a new draft",
            description = "From `content` when sent, else a copy of the newest version. Refused while the layout "
                    + "already has a draft or a version waiting for review.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Started", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"201 CREATED\",\"message\":\"Draft started\",\"data\":"
                    + SeatingExamples.LAYOUT + "}"))),
            @ApiResponse(responseCode = "409", description = "A draft or a submitted version is open",
                    content = @Content(examples = @ExampleObject(value = """
                            {"code":"409 CONFLICT","message":"This layout already has a draft (version 2). Edit that one.",
                             "data":{"errorCode":"OPEN_VERSION_EXISTS","number":2,"status":"DRAFT"}}""")))
    })
    public ResponseEntity<ApiResult<LayoutDTO>> startDraft(@PathVariable UUID layoutId,
                                                           @RequestBody(required = false) LayoutContentRequestDTO request,
                                                           Authentication authentication) {
        Object content = request == null ? null : request.getContent();
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.created("Draft started",
                layouts.startDraft(SeatingCaller.of(authentication), layoutId, content)));
    }

    @GetMapping("/{layoutId}/versions/{number}")
    @PreAuthorize(READERS)
    @Operation(summary = "One version, with its map",
            description = "A draft is seen by its owner and InnBucks staff only. Keep `revision` for the save.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The version", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Version retrieved\",\"data\":"
                    + SeatingExamples.VERSION + "}"))),
            @ApiResponse(responseCode = "404", description = "Unknown, or a draft the caller can't see",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.VERSION_404)))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> getVersion(@PathVariable UUID layoutId,
                                                                  @PathVariable int number,
                                                                  Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Version retrieved",
                layouts.getVersion(SeatingCaller.of(authentication), layoutId, number)));
    }

    @PutMapping("/{layoutId}/versions/{number}")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Save a draft",
            description = """
                    Replaces the draft's map. Send the `revision` you loaded: if someone saved the draft since,
                    the save is a 409 and nothing changes. The answer carries the new revision for the next save.
                    Only a DRAFT can be saved.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Saved", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Draft saved\",\"data\":"
                    + SeatingExamples.VERSION + "}"))),
            @ApiResponse(responseCode = "400", description = MAP_400, content = @Content(examples =
            @ExampleObject(value = SeatingExamples.VALIDATION_400))),
            @ApiResponse(responseCode = "409", description = "Saved by someone else since, or not a draft",
                    content = @Content(examples = {
                            @ExampleObject(name = "Changed", value = """
                                    {"code":"409 CONFLICT","message":"Someone else saved this draft after you opened it. Reload it and make your change again.",
                                     "data":{"errorCode":"LAYOUT_CHANGED","revision":4}}"""),
                            @ExampleObject(name = "Not a draft", value = SeatingExamples.NOT_DRAFT_409)}))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> saveDraft(@PathVariable UUID layoutId,
                                                                 @PathVariable int number,
                                                                 @Valid @RequestBody SaveDraftRequestDTO request,
                                                                 Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Draft saved", layouts.saveDraft(SeatingCaller.of(authentication),
                layoutId, number, request.getRevision(), request.getContent())));
    }

    @DeleteMapping("/{layoutId}/versions/{number}")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Delete a draft")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Deleted", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Draft deleted\",\"data\":null}"))),
            @ApiResponse(responseCode = "409", description = "Not a draft", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.NOT_DRAFT_409)))
    })
    public ResponseEntity<ApiResult<Void>> deleteDraft(@PathVariable UUID layoutId, @PathVariable int number,
                                                       Authentication authentication) {
        layouts.deleteDraft(SeatingCaller.of(authentication), layoutId, number);
        return ResponseEntity.ok(ApiResult.ok("Draft deleted", null));
    }

    // ------------------------------------------------------------ review (TIC-12)

    @PostMapping("/{layoutId}/versions/{number}/submit")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Send a draft for review",
            description = """
                    The layout's owner (or InnBucks, for a shared layout) sends a DRAFT to InnBucks for review.
                    Send the `revision` you last loaded or saved: if someone saved the draft since, it is a 409
                    and nothing is sent. The map is checked again. Once SUBMITTED the version can't be edited
                    and no new draft can be started until it is decided or withdrawn. InnBucks staff are told
                    (bell and email).""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Submitted", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Sent for review\",\"data\":"
                    + SeatingExamples.SUBMITTED_VERSION + "}"))),
            @ApiResponse(responseCode = "400", description = MAP_400 + ", or no revision",
                    content = @Content(examples = {
                            @ExampleObject(name = "Map", value = SeatingExamples.VALIDATION_400),
                            @ExampleObject(name = "Revision", value = """
                                    {"code":"400 BAD_REQUEST","message":"Validation failed",
                                     "data":{"revision":"Send the revision you loaded."}}""")})),
            @ApiResponse(responseCode = "403", description = "A shared layout, for an organizer",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.SHARED_LAYOUT_403))),
            @ApiResponse(responseCode = "404", description = "Unknown, or a layout the caller can't see",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.LAYOUT_404))),
            @ApiResponse(responseCode = "409", description = "Saved by someone else since, or not a draft",
                    content = @Content(examples = {
                            @ExampleObject(name = "Changed", value = """
                                    {"code":"409 CONFLICT","message":"Someone else saved this draft after you opened it. Reload it and check it before sending it for review.",
                                     "data":{"errorCode":"LAYOUT_CHANGED","revision":4}}"""),
                            @ExampleObject(name = "Not a draft", value = """
                                    {"code":"409 CONFLICT","message":"Only a draft can be sent for review.",
                                     "data":{"errorCode":"VERSION_NOT_DRAFT","status":"SUBMITTED"}}""")}))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> submit(@PathVariable UUID layoutId, @PathVariable int number,
                                                              @Valid @RequestBody SubmitVersionRequestDTO request,
                                                              Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Sent for review",
                review.submit(SeatingCaller.of(authentication), layoutId, number, request.getRevision())));
    }

    @PostMapping("/{layoutId}/versions/{number}/withdraw")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Take a submitted version back to a draft",
            description = "The owner withdraws a version waiting for review, to change it. It becomes a DRAFT "
                    + "again and can be edited and sent again. Nobody is told.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Withdrawn", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Withdrawn from review\",\"data\":"
                    + SeatingExamples.VERSION + "}"))),
            @ApiResponse(responseCode = "409", description = "Not waiting for review", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"409 CONFLICT","message":"Only a version waiting for review can be withdrawn.",
                     "data":{"errorCode":"VERSION_NOT_SUBMITTED","status":"APPROVED"}}""")))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> withdraw(@PathVariable UUID layoutId,
                                                                @PathVariable int number,
                                                                Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Withdrawn from review",
                review.withdraw(SeatingCaller.of(authentication), layoutId, number)));
    }

    @PostMapping("/{layoutId}/versions/{number}/approve")
    @PreAuthorize(REVIEWERS)
    @Operation(summary = "Approve a submitted version",
            description = """
                    SUPER_ADMIN or PRODUCT_MANAGER. The version becomes APPROVED and never changes again: it is
                    public by its id and can be used for an event's seating plan. Who approved is recorded on
                    the version (`decidedBy`, shown to staff only). The organizer is told.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Approved", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Layout approved\",\"data\":"
                    + SeatingExamples.APPROVED_VERSION_STAFF + "}"))),
            @ApiResponse(responseCode = "403", description = "Not SUPER_ADMIN or PRODUCT_MANAGER",
                    content = @Content(examples = @ExampleObject(value = """
                            {"code":"403 FORBIDDEN","message":"Forbidden - you do not have the required role (SUPER_ADMIN or PRODUCT_MANAGER)",
                             "data":null}"""))),
            @ApiResponse(responseCode = "404", description = "Unknown layout or version",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.VERSION_404))),
            @ApiResponse(responseCode = "409", description = "Not waiting for review (already decided, or "
                    + "withdrawn)", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.NOT_SUBMITTED_409)))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> approve(@PathVariable UUID layoutId,
                                                               @PathVariable int number,
                                                               Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Layout approved",
                review.approve(SeatingCaller.of(authentication), layoutId, number)));
    }

    @PostMapping("/{layoutId}/versions/{number}/reject")
    @PreAuthorize(REVIEWERS)
    @Operation(summary = "Reject a submitted version, saying why",
            description = """
                    SUPER_ADMIN or PRODUCT_MANAGER. `reason` is required: it is kept on the version and sent to
                    the organizer. A rejected version never changes again; to try again the owner starts a new
                    draft (it copies the newest version), changes it and sends it again.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Rejected", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Layout rejected\",\"data\":"
                    + SeatingExamples.REJECTED_VERSION_STAFF + "}"))),
            @ApiResponse(responseCode = "400", description = "No reason", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"Validation failed",
                     "data":{"reason":"Say why it is rejected."}}"""))),
            @ApiResponse(responseCode = "403", description = "Not SUPER_ADMIN or PRODUCT_MANAGER",
                    content = @Content(examples = @ExampleObject(value = """
                            {"code":"403 FORBIDDEN","message":"Forbidden - you do not have the required role (SUPER_ADMIN or PRODUCT_MANAGER)",
                             "data":null}"""))),
            @ApiResponse(responseCode = "409", description = "Not waiting for review", content = @Content(examples =
            @ExampleObject(value = """
                    {"code":"409 CONFLICT","message":"Only a version waiting for review can be rejected.",
                     "data":{"errorCode":"VERSION_NOT_SUBMITTED","status":"REJECTED"}}""")))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> reject(@PathVariable UUID layoutId,
                                                              @PathVariable int number,
                                                              @Valid @RequestBody RejectVersionRequestDTO request,
                                                              Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Layout rejected",
                review.reject(SeatingCaller.of(authentication), layoutId, number, request.getReason())));
    }

    @GetMapping("/review-queue")
    @PreAuthorize(STAFF_READERS)
    @Operation(summary = "Versions waiting for review",
            description = "InnBucks staff. Every SUBMITTED version of a layout that is not deleted, oldest "
                    + "submission first, without the map. Open one with GET .../versions/{number}.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "A page of versions", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Review queue retrieved\",\"data\":"
                    + "{\"content\":[" + SeatingExamples.QUEUE_ITEM + "],\"totalElements\":1,\"totalPages\":1,"
                    + "\"number\":0,\"size\":20}}")))
    })
    public ResponseEntity<ApiResult<Page<ReviewQueueItemDTO>>> reviewQueue(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Review queue retrieved",
                review.queue(SeatingCaller.of(authentication), page, size)));
    }

    @GetMapping("/approved/{versionId}")
    @SecurityRequirements
    @Operation(summary = "An approved version, for anyone",
            description = """
                    No sign-in. An APPROVED version never changes, so the answer is cached for a year
                    (`Cache-Control: public, max-age=31536000, immutable`) with an `ETag`; send it back as
                    `If-None-Match` for a 304. It carries nothing that can change (no layout or venue name).
                    Anything not approved is a 404.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The version", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Version retrieved\",\"data\":"
                    + SeatingExamples.APPROVED_VERSION + "}"))),
            @ApiResponse(responseCode = "304", description = "Unchanged since your copy"),
            @ApiResponse(responseCode = "404", description = "Unknown, or not approved",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.VERSION_404)))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> approved(
            @Parameter(description = "The version's id") @PathVariable UUID versionId,
            @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch) {
        LayoutVersionDTO version = layouts.approved(versionId);
        String etag = "\"" + versionId + "\"";
        CacheControl cache = CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();
        if (etag.equals(ifNoneMatch)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).cacheControl(cache).build();
        }
        return ResponseEntity.ok().eTag(etag).cacheControl(cache).body(ApiResult.ok("Version retrieved", version));
    }

    // ------------------------------------------------------------ image (TIC-2)

    @PostMapping(value = "/{layoutId}/versions/{number}/image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(WRITERS)
    @Operation(summary = "Give a draft its backdrop image",
            description = """
                    Multipart, one part named `image`: PNG, JPEG or WebP, at most 10 MB, 25 megapixels and 16384
                    pixels a side, at least 512 pixels wide. **SVG is never accepted.** The type is read from the
                    file's bytes, never its name. About 2048 pixels wide is best.

                    The image is re-encoded (location data and anything hidden in the file are dropped) and served
                    at 2048 and 1024 pixels wide, never wider than what you sent: JPEG, or PNG when it has
                    transparency. The answer is the version with `image`: its `url`, `width` and `height` (the
                    largest file) and every size. Points in the map are fractions of the image, 0 to 1 from its
                    top left.

                    A DRAFT of a venue layout only; it replaces the draft's image. Its `revision` does not change,
                    so a map save with the revision you loaded still goes through. A new draft and a copy keep
                    the image of the version they start from.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The version with its image", content = @Content(
                    examples = @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Image saved\",\"data\":"
                            + SeatingExamples.VERSION_WITH_IMAGE + "}"))),
            @ApiResponse(responseCode = "400", description = "Not an image we accept", content = @Content(examples = {
                    @ExampleObject(name = "No file", value = """
                            {"code":"400 BAD_REQUEST","message":"Choose an image to upload.",
                             "data":{"errorCode":"IMAGE_REQUIRED"}}"""),
                    @ExampleObject(name = "Type", value = """
                            {"code":"400 BAD_REQUEST","message":"Upload a PNG, JPEG or WebP image. SVG and other types aren't accepted.",
                             "data":{"errorCode":"IMAGE_TYPE"}}"""),
                    @ExampleObject(name = "Over 10 MB", value = """
                            {"code":"400 BAD_REQUEST","message":"The image is larger than 10 MB. A PNG or JPEG about 2048 pixels wide is enough.",
                             "data":{"errorCode":"IMAGE_TOO_LARGE"}}"""),
                    @ExampleObject(name = "Too many pixels", value = """
                            {"code":"400 BAD_REQUEST","message":"The image is 8000 × 6000 pixels. Send at most 25 megapixels and 16384 pixels a side; about 2048 pixels wide is enough.",
                             "data":{"errorCode":"IMAGE_TOO_MANY_PIXELS","width":8000,"height":6000}}"""),
                    @ExampleObject(name = "Too small", value = """
                            {"code":"400 BAD_REQUEST","message":"The image is 300 pixels wide. Send at least 512; about 2048 is best.",
                             "data":{"errorCode":"IMAGE_TOO_SMALL","width":300,"height":200}}"""),
                    @ExampleObject(name = "Unreadable", value = """
                            {"code":"400 BAD_REQUEST","message":"We couldn't read this image. Export it again as a PNG or an RGB JPEG.",
                             "data":{"errorCode":"IMAGE_UNREADABLE"}}"""),
                    @ExampleObject(name = "Vehicle layout", value = """
                            {"code":"400 BAD_REQUEST","message":"A vehicle layout has no image: apps draw its seat grid.",
                             "data":{"errorCode":"VEHICLE_HAS_NO_IMAGE"}}""")})),
            @ApiResponse(responseCode = "403", description = "A shared layout", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.SHARED_LAYOUT_403))),
            @ApiResponse(responseCode = "404", description = "A layout or version the caller can't see",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.VERSION_404))),
            @ApiResponse(responseCode = "409", description = "Not a draft", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.NOT_DRAFT_409))),
            @ApiResponse(responseCode = "503", description = "Another image is being processed", content = @Content(
                    examples = @ExampleObject(value = """
                            {"code":"503 SERVICE_UNAVAILABLE","message":"Another image is being processed. Try again in a moment.",
                             "data":{"errorCode":"IMAGE_BUSY"}}""")))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> uploadImage(
            @PathVariable UUID layoutId, @PathVariable int number,
            @RequestParam(value = "image", required = false) MultipartFile image,
            Authentication authentication) throws java.io.IOException {
        byte[] bytes = image == null ? null : image.getBytes();
        return ResponseEntity.ok(ApiResult.ok("Image saved",
                images.upload(SeatingCaller.of(authentication), layoutId, number, bytes)));
    }

    @DeleteMapping("/{layoutId}/versions/{number}/image")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Remove a draft's backdrop image",
            description = "A DRAFT only. The answer is the version without `image`. A draft with no image is "
                    + "answered as it is.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The version", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"Image removed\",\"data\":"
                    + SeatingExamples.VERSION + "}"))),
            @ApiResponse(responseCode = "403", description = "A shared layout", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.SHARED_LAYOUT_403))),
            @ApiResponse(responseCode = "404", description = "A layout or version the caller can't see",
                    content = @Content(examples = @ExampleObject(value = SeatingExamples.VERSION_404))),
            @ApiResponse(responseCode = "409", description = "Not a draft", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.NOT_DRAFT_409)))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> removeImage(@PathVariable UUID layoutId,
                                                                   @PathVariable int number,
                                                                   Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Image removed",
                images.remove(SeatingCaller.of(authentication), layoutId, number)));
    }

    // ------------------------------------------------- section view photos (TIC-145)

    @PostMapping(value = "/{layoutId}/versions/{number}/sections/{code}/view-photo",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(WRITERS)
    @Operation(summary = "Give a section a photo of its view",
            description = """
                    Multipart, one part named `image`, with the backdrop's rules: PNG, JPEG or WebP, at most 10 MB,
                    25 megapixels and 16384 pixels a side, at least 512 pixels wide, never SVG. Re-encoded the
                    same way (location data and anything hidden in the file dropped) and served 1024 and 2048
                    wide.

                    `code` is a section of the draft's map, in any letter case; the photo is kept under the map's
                    own spelling. It replaces the section's photo. The answer is the version, whose `viewPhotos`
                    maps each section code to its photo. Photos sit beside the map, never inside `content`, so a
                    map save never sends them back, and the draft's `revision` does not change.

                    A DRAFT of a venue layout only. A map save that removes a section removes its photo. A new
                    draft and a copy keep the photos; once submitted, they never change. InnBucks sees them when
                    reviewing the version.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The version with its photos", content = @Content(
                    examples = @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"View photo saved\","
                            + "\"data\":" + SeatingExamples.VERSION_WITH_VIEW_PHOTO + "}"))),
            @ApiResponse(responseCode = "400", description = "Not an image we accept", content = @Content(examples = {
                    @ExampleObject(name = "Type", value = """
                            {"code":"400 BAD_REQUEST","message":"Upload a PNG, JPEG or WebP image. SVG and other types aren't accepted.",
                             "data":{"errorCode":"IMAGE_TYPE"}}"""),
                    @ExampleObject(name = "Too small", value = """
                            {"code":"400 BAD_REQUEST","message":"The image is 300 pixels wide. Send at least 512; about 2048 is best.",
                             "data":{"errorCode":"IMAGE_TOO_SMALL","width":300,"height":200}}""")})),
            @ApiResponse(responseCode = "403", description = "A shared layout", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.SHARED_LAYOUT_403))),
            @ApiResponse(responseCode = "404", description = "A layout, version or section the caller can't see",
                    content = @Content(examples = {
                            @ExampleObject(name = "Version", value = SeatingExamples.VERSION_404),
                            @ExampleObject(name = "Section", value = SeatingExamples.SECTION_404)})),
            @ApiResponse(responseCode = "409", description = "Not a draft", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.NOT_DRAFT_409))),
            @ApiResponse(responseCode = "503", description = "Another image is being processed", content = @Content(
                    examples = @ExampleObject(value = """
                            {"code":"503 SERVICE_UNAVAILABLE","message":"Another image is being processed. Try again in a moment.",
                             "data":{"errorCode":"IMAGE_BUSY"}}""")))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> uploadViewPhoto(
            @PathVariable UUID layoutId, @PathVariable int number, @PathVariable String code,
            @RequestParam(value = "image", required = false) MultipartFile image,
            Authentication authentication) throws java.io.IOException {
        byte[] bytes = image == null ? null : image.getBytes();
        return ResponseEntity.ok(ApiResult.ok("View photo saved",
                images.uploadViewPhoto(SeatingCaller.of(authentication), layoutId, number, code, bytes)));
    }

    @DeleteMapping("/{layoutId}/versions/{number}/sections/{code}/view-photo")
    @PreAuthorize(WRITERS)
    @Operation(summary = "Remove a section's view photo",
            description = "A DRAFT only. The answer is the version without that photo. A section with none is "
                    + "answered as it is.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The version", content = @Content(examples =
            @ExampleObject(value = "{\"code\":\"200 OK\",\"message\":\"View photo removed\",\"data\":"
                    + SeatingExamples.VERSION + "}"))),
            @ApiResponse(responseCode = "403", description = "A shared layout", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.SHARED_LAYOUT_403))),
            @ApiResponse(responseCode = "404", description = "A layout, version or section the caller can't see",
                    content = @Content(examples = {
                            @ExampleObject(name = "Version", value = SeatingExamples.VERSION_404),
                            @ExampleObject(name = "Section", value = SeatingExamples.SECTION_404)})),
            @ApiResponse(responseCode = "409", description = "Not a draft", content = @Content(examples =
            @ExampleObject(value = SeatingExamples.NOT_DRAFT_409)))
    })
    public ResponseEntity<ApiResult<LayoutVersionDTO>> removeViewPhoto(@PathVariable UUID layoutId,
                                                                       @PathVariable int number,
                                                                       @PathVariable String code,
                                                                       Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("View photo removed",
                images.removeViewPhoto(SeatingCaller.of(authentication), layoutId, number, code)));
    }

    @GetMapping("/images/{hash:[0-9a-f]+}/{width:[0-9]+}.{extension:jpg|png}")
    @SecurityRequirements
    @Operation(summary = "A layout image file, for anyone",
            description = """
                    No sign-in. Use the `url` (or a `sizes[].url`) a layout version gives; never build one. A file
                    never changes, so it is served `Cache-Control: public, max-age=31536000, immutable`.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The image (image/jpeg or image/png)"),
            @ApiResponse(responseCode = "304", description = "Unchanged since your copy"),
            @ApiResponse(responseCode = "404", description = "No such file")
    })
    public ResponseEntity<byte[]> imageFile(@PathVariable String hash, @PathVariable int width,
                                            @PathVariable String extension,
                                            @RequestHeader(value = "If-None-Match", required = false)
                                            String ifNoneMatch) {
        String etag = "\"" + hash + "-" + width + "\"";
        CacheControl cache = CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();
        byte[] file = images.file(hash, width, extension).orElse(null);
        if (file == null) {
            return ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build();
        }
        if (etag.equals(ifNoneMatch)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).cacheControl(cache).build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(LayoutImages.contentType(extension)))
                .eTag(etag)
                .cacheControl(cache)
                // The bytes are ours (re-encoded), but never let a browser read
                // them as anything but the image type we name.
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .body(file);
    }
}
