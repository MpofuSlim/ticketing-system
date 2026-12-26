package com.innbucks.seatservice.controller;

import com.innbucks.seatservice.dto.ApiResult;
import com.innbucks.seatservice.dto.CategoryCapacityDTO;
import com.innbucks.seatservice.dto.CreateCategoryRequestDTO;
import com.innbucks.seatservice.dto.CreateCategoryResponseDTO;
import com.innbucks.seatservice.dto.EventAnalyticsDTO;
import com.innbucks.seatservice.dto.PriceChangeDTO;
import com.innbucks.seatservice.dto.PriceTiersRequestDTO;
import com.innbucks.seatservice.dto.UpdateCategoryRequestDTO;
import com.innbucks.seatservice.security.JwtAuthDetails;
import com.innbucks.seatservice.service.SeatCategoryAnalyticsService;
import com.innbucks.seatservice.service.SeatCategoryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/seat-categories")
@RequiredArgsConstructor
@Slf4j
@Validated  // makes @Min/@Max fire on @RequestParam pagination params (caps DoS via size=999999)
@Tag(name = "Seat Categories", description = "Manage seat categories for events.")
public class SeatCategoryController {

    private final SeatCategoryService categoryService;
    private final SeatCategoryAnalyticsService analyticsService;

    @org.springframework.beans.factory.annotation.Value("${innbucks.internal-api-token:}")
    private String internalApiToken;

    /**
     * Upper bound on @RequestParam {@code size} across listing endpoints.
     * Stops a hostile {@code size=999999} from materialising the entire
     * per-category bookings list (could be tens of thousands of rows) in
     * a single request. 100 is generous for the kiosk/admin scroll UX,
     * a 400 for everyone else.
     */
    private static final int MAX_PAGE_SIZE = 100;

    @GetMapping
    @SecurityRequirements()
    @Operation(summary = "List categories by event",
            description = "Returns all active seat categories for a given event, each with a live "
                    + "`availableSeats` = totalSeats − active (PENDING + CONFIRMED) bookings, so the FE can "
                    + "show tickets remaining per category and customers can track seats left as they sell. "
                    + "If booking-service is unreachable this degrades to the stored mirror rather than "
                    + "failing the listing. `price` is the full price; `currentPrice` is what a booking made "
                    + "now pays (the ACTIVE tier's price, named by `currentTierName`), so show `currentPrice` as "
                    + "the ticket price. `priceTiers` lists every tier in the order they apply, each with "
                    + "`sold`, `remaining` and `status` (ACTIVE / UPCOMING / ENDED / SOLD_OUT); counts are left "
                    + "out when booking-service cannot be asked. Public read.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Categories returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CreateCategoryResponseDTO.class),
                            examples = @ExampleObject(name = "Categories by event", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Categories retrieved successfully",
                                      "data": [
                                        {
                                          "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "name": "VIP",
                                          "description": "Front rows",
                                          "price": 150.00,
                                          "currentPrice": 100.00,
                                          "currentTierName": "Early bird",
                                          "priceTiers": [
                                            { "id": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "name": "Early bird", "price": 100.00,
                                              "startsAt": null, "endsAt": "2026-09-08T23:59:59+02:00", "quantity": 100, "maxPerCustomer": 4, "refundsReopen": true, "sold": 37, "remaining": 63, "status": "ACTIVE" },
                                            { "id": "7d2f3e4a-5b6c-4d7e-9f8a-0b1c2d3e4f5a", "name": "Phase 1", "price": 120.00,
                                              "startsAt": null, "endsAt": "2026-09-20T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true, "sold": 0, "status": "UPCOMING" }
                                          ],
                                          "availableSeats": 13,
                                          "sections": [
                                            { "section": "A", "seatCount": 25 },
                                            { "section": "B", "seatCount": 25 }
                                          ]
                                        },
                                        {
                                          "seatCategoryId": "9e2c5b4f-2d1f-4a28-8b1c-2e5c8a7b6d22",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "name": "GA",
                                          "description": "General admission",
                                          "price": 60.00,
                                          "currentPrice": 60.00,
                                          "currentTierName": null,
                                          "priceTiers": [],
                                          "availableSeats": 38,
                                          "sections": [
                                            { "section": "F", "seatCount": 50 }
                                          ]
                                        }
                                      ]
                                    }
                                    """)
                    )
            )
    })
    public ResponseEntity<ApiResult<List<CreateCategoryResponseDTO>>> getByEvent(
            @Parameter(description = "Event UUID") @RequestParam UUID eventId
    ) {
        log.debug("GET /seat-categories eventId={}", eventId);
        // TIC-186: only a caller with no session may reuse the counts for 5 s.
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean anonymous = auth == null || !auth.isAuthenticated()
                || auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken;
        List<CreateCategoryResponseDTO> result = categoryService.getCategoriesByEvent(eventId, anonymous);
        return ResponseEntity.ok(ApiResult.ok("Categories retrieved successfully", result));
    }

    @GetMapping("/by-events")
    @SecurityRequirements()
    @Operation(summary = "List categories of several events",
            description = "The same listing as `GET /seat-categories?eventId=`, for up to 100 events in one call, as "
                    + "one flat list: each category carries its `eventId`, and an event with no category is simply "
                    + "absent. event-service uses it to put a \"from\" price on every event of a list page with one "
                    + "call. `currentPrice`, `priceTiers` and `availableSeats` are worked out live, exactly as for "
                    + "one event. Public read.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Categories returned",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Two events", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Categories retrieved successfully",
                                      "data": [
                                        {
                                          "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "name": "VIP",
                                          "description": "Front rows",
                                          "price": 150.00,
                                          "currentPrice": 100.00,
                                          "currentTierName": "Early bird",
                                          "priceTiers": [
                                            { "id": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "name": "Early bird", "price": 100.00,
                                              "endsAt": "2026-09-08T23:59:59+02:00", "quantity": 100, "sold": 37, "remaining": 63, "status": "ACTIVE" }
                                          ],
                                          "availableSeats": 13,
                                          "sections": [ { "section": "A", "seatCount": 25 }, { "section": "B", "seatCount": 25 } ]
                                        },
                                        {
                                          "seatCategoryId": "1b2c3d4e-5f60-7182-93a4-b5c6d7e8f901",
                                          "eventId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
                                          "name": "General",
                                          "description": "General admission",
                                          "price": 50.00,
                                          "currentPrice": 50.00,
                                          "currentTierName": null,
                                          "priceTiers": [],
                                          "availableSeats": 200,
                                          "sections": [ { "section": "F", "seatCount": 200 } ]
                                        }
                                      ]
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "More than 100 events, or an id that is not a UUID",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Too many events", value = """
                                    { "code": "400 BAD_REQUEST", "message": "At most 100 events per request.", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<List<CreateCategoryResponseDTO>>> getByEvents(
            @Parameter(description = "Event UUIDs, comma-separated (at most 100)") @RequestParam List<UUID> eventIds
    ) {
        log.debug("GET /seat-categories/by-events events={}", eventIds == null ? 0 : eventIds.size());
        List<CreateCategoryResponseDTO> result = categoryService.getCategoriesByEvents(eventIds);
        return ResponseEntity.ok(ApiResult.ok("Categories retrieved successfully", result));
    }

    @GetMapping("/{id}")
    @SecurityRequirements()
    @Operation(summary = "Get category capacity",
            description = "Returns a single category's capacity + pricing (totalSeats, availableSeats, price, "
                    + "priceTiers, eventId). Used by booking-service to seed its per-category ticket inventory "
                    + "counter and price a booking: it prices each ticket from `priceTiers`, counting the tickets "
                    + "each tier has sold itself. The tiers carry their terms only (no counts or status); the "
                    + "list endpoint shows those. Public read.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Category found",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CategoryCapacityDTO.class),
                            examples = @ExampleObject(name = "Category capacity", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Category retrieved successfully",
                                      "data": {
                                        "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "name": "VIP",
                                        "price": 150.00,
                                        "priceTiers": [
                                          { "id": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "name": "Early bird", "price": 100.00,
                                            "startsAt": null, "endsAt": "2026-09-08T23:59:59+02:00", "quantity": 100, "maxPerCustomer": 4, "refundsReopen": true },
                                          { "id": "7d2f3e4a-5b6c-4d7e-9f8a-0b1c2d3e4f5a", "name": "Phase 1", "price": 120.00,
                                            "startsAt": null, "endsAt": "2026-09-20T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true }
                                        ],
                                        "totalSeats": 50,
                                        "availableSeats": 50
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Category not found",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "Seat category not found",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<CategoryCapacityDTO>> getCategoryCapacity(
            @Parameter(description = "Seat category UUID") @PathVariable UUID id
    ) {
        log.debug("GET one seat category id={}", id);
        CategoryCapacityDTO result = categoryService.getCategoryCapacity(id);
        return ResponseEntity.ok(ApiResult.ok("Category retrieved successfully", result));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN')")
    @Operation(summary = "Create category",
            description = "Creates a seat category for an event. Requires EVENT_ORGANIZER role. Optional "
                    + "`priceTiers` (each { name, price, startsAt?, endsAt?, quantity?, maxPerCustomer?, "
                    + "refundsReopen? }, in the order they apply) sell tickets below `price` in phases: the "
                    + "first tier open is the price. A tier opens at startsAt (or as the tiers before it "
                    + "close) and closes at endsAt or after quantity tickets, whichever comes first. "
                    + "maxPerCustomer caps one buyer's tickets at the tier (the rest cost the next tier's "
                    + "price); refundsReopen false keeps a refunded ticket's place taken. startsAt and "
                    + "endsAt are the organizer's local time with no zone, e.g. 2026-09-08T23:59:59.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201",
                    description = "Category created",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CreateCategoryResponseDTO.class),
                            examples = @ExampleObject(name = "Category created", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Seat category created successfully",
                                      "data": {
                                        "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "name": "VIP",
                                        "description": "Front rows",
                                        "price": 150.00,
                                        "currentPrice": 100.00,
                                        "currentTierName": "Early bird",
                                        "priceTiers": [
                                          { "id": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "name": "Early bird", "price": 100.00,
                                            "startsAt": null, "endsAt": "2026-09-08T23:59:59+02:00", "quantity": 100, "maxPerCustomer": 4, "refundsReopen": true, "sold": 0, "remaining": 100, "status": "ACTIVE" },
                                          { "id": "7d2f3e4a-5b6c-4d7e-9f8a-0b1c2d3e4f5a", "name": "Phase 1", "price": 120.00,
                                            "startsAt": null, "endsAt": "2026-09-20T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true, "sold": 0, "status": "UPCOMING" }
                                        ],
                                        "availableSeats": 50,
                                        "sections": [
                                          { "section": "A", "seatCount": 25, "imageUrl": "https://cdn.innbucks.co.zw/sections/vip-a.png" },
                                          { "section": "B", "seatCount": 25, "imageUrl": null }
                                        ]
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated but not EVENT_ORGANIZER"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Validation or domain error",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Tier not below the price", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "The price of \\"Early bird\\" must be lower than the ticket price (150.00).",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Tier never closes", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "\\"Early bird\\" needs an end date, a number of tickets, or both.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Tier already over", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "The end of \\"Early bird\\" must be in the future.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Field validation", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "priceTiers[0].price": "Tier price must be greater than 0" }
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
                    description = "The event has no room for it, or already has a category of that name",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "More seats than the event's capacity", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "This event's seat categories already account for 80 of 100 seats. Adding 30 more would exceed the event's capacity by 10. Raise the event's capacity or reduce this category.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Name already used", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "Category 'VIP' already exists for this event",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Too many ticket types", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "This event already has 100 ticket types, and an event can have at most 100.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Too many sections", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "This event's ticket types already have 480 sections. Adding 30 more would pass the most an event can have, which is 500.",
                                              "data": null
                                            }
                                            """)
                            }))
    })
    public ResponseEntity<ApiResult<CreateCategoryResponseDTO>> createCategory(
            @Valid @RequestBody CreateCategoryRequestDTO request,
            Authentication authentication,
            HttpServletRequest httpRequest
    ) {
        String requesterEmail = authentication.getName();
        UUID callerOrganizerUuid = organizerUuid(authentication);
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        String authHeader = httpRequest.getHeader("Authorization");
        log.info("POST /seat-categories eventId={} name={} requesterEmail={} isAdmin={}",
                request.getEventId(), request.getName(), requesterEmail, isAdmin);
        CreateCategoryResponseDTO created = categoryService.createCategory(
                request, callerOrganizerUuid, requesterEmail, isAdmin, authHeader);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Seat category created successfully", created));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN')")
    @Operation(summary = "Update category",
            description = "Updates a seat category's name, description, and price. The seat layout "
                    + "(sections / total seats) and the owning event are immutable here — changing them "
                    + "would collide with live bookings. Requires the owning "
                    + "EVENT_ORGANIZER or SUPER_ADMIN. Returns the updated category in the same shape as the "
                    + "list endpoint (its sections, live availableSeats).")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Category updated",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CreateCategoryResponseDTO.class),
                            examples = @ExampleObject(name = "Category updated", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Seat category updated successfully",
                                      "data": {
                                        "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "name": "VIP",
                                        "description": "Premium front-row seats, now with lounge access",
                                        "price": 160.00,
                                        "currentPrice": 100.00,
                                        "currentTierName": "Early bird",
                                        "priceTiers": [
                                          { "id": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "name": "Early bird", "price": 100.00,
                                            "startsAt": null, "endsAt": "2026-09-08T23:59:59+02:00", "quantity": 100, "maxPerCustomer": 4, "refundsReopen": true, "sold": 37, "remaining": 63, "status": "ACTIVE" },
                                          { "id": "7d2f3e4a-5b6c-4d7e-9f8a-0b1c2d3e4f5a", "name": "Phase 1", "price": 120.00,
                                            "startsAt": null, "endsAt": "2026-09-20T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true, "sold": 0, "status": "UPCOMING" }
                                        ],
                                        "availableSeats": 37,
                                        "sections": [
                                          { "section": "A", "seatCount": 25 },
                                          { "section": "B", "seatCount": 25 }
                                        ]
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Validation error (blank name, non-positive price, price not above an open price tier)",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Bad price", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Price must be greater than 0.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Price not above an open tier", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "The ticket price must be higher than the price tier \\"Phase 1\\" (120.00). Lower or remove that tier first.",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated but not the owning EVENT_ORGANIZER / SUPER_ADMIN"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Category not found",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "Seat category not found",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
                    description = "Another live category in the event already uses that name",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Duplicate name", value = """
                                    {
                                      "code": "409 CONFLICT",
                                      "message": "Category 'VIP' already exists for this event",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<CreateCategoryResponseDTO>> updateCategory(
            @Parameter(description = "Seat category UUID") @PathVariable UUID id,
            @Valid @RequestBody UpdateCategoryRequestDTO request,
            Authentication authentication,
            HttpServletRequest httpRequest
    ) {
        String requesterEmail = authentication.getName();
        UUID callerOrganizerUuid = organizerUuid(authentication);
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        String authHeader = httpRequest.getHeader("Authorization");
        log.info("PUT /seat-categories/{} name={} requesterEmail={} isAdmin={}",
                id, request.getName(), requesterEmail, isAdmin);
        CreateCategoryResponseDTO updated = categoryService.updateCategory(
                id, request, callerOrganizerUuid, requesterEmail, isAdmin, authHeader);
        return ResponseEntity.ok(ApiResult.ok("Seat category updated successfully", updated));
    }

    @PutMapping("/{id}/price-tiers")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN')")
    @Operation(summary = "Set the price tiers",
            description = "Replaces the category's price tiers with `tiers`, in the order they apply (e.g. Early "
                    + "bird, then Phase 1); `[]` removes them all. The first tier still open is the price, and once "
                    + "all have closed the category's `price` applies. A tier opens at `startsAt` (none: as "
                    + "the tiers before it close) and closes at `endsAt` or after `quantity` tickets, whichever "
                    + "comes first; it needs at least one of the two. `maxPerCustomer` caps how many tickets one "
                    + "buyer (by phone, else email) gets at the tier; their further tickets cost the next open "
                    + "tier's price. `refundsReopen` (default true) false keeps a refunded ticket's place "
                    + "taken; an expired, unpaid hold always frees its place. The whole list is replaced, so "
                    + "send every field you want to keep. **Send the `id` of every "
                    + "tier you keep**, so the tickets it has sold still count toward its quantity; a tier without "
                    + "an id is new, and a stored tier left out is deleted. `startsAt` and `endsAt` are the "
                    + "organizer's local time with no zone (2026-09-08T23:59:59 runs through 8 September). Each tier's price must be "
                    + "lower than the category's price. Tickets already booked keep the price they were booked "
                    + "at. Requires the owning EVENT_ORGANIZER or SUPER_ADMIN. Returns the category in the list "
                    + "endpoint's shape.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Price tiers set",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CreateCategoryResponseDTO.class),
                            examples = @ExampleObject(name = "Price tiers set", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Price tiers set",
                                      "data": {
                                        "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "name": "VIP",
                                        "description": "Premium front-row seats, now with lounge access",
                                        "price": 160.00,
                                        "currentPrice": 100.00,
                                        "currentTierName": "Early bird",
                                        "priceTiers": [
                                          { "id": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "name": "Early bird", "price": 100.00,
                                            "startsAt": null, "endsAt": "2026-09-08T23:59:59+02:00", "quantity": 150, "maxPerCustomer": 4, "refundsReopen": false, "sold": 37, "remaining": 113, "status": "ACTIVE" },
                                          { "id": "7d2f3e4a-5b6c-4d7e-9f8a-0b1c2d3e4f5a", "name": "Phase 1", "price": 120.00,
                                            "startsAt": null, "endsAt": "2026-09-20T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true, "sold": 0, "status": "UPCOMING" },
                                          { "id": "8e3a4f5b-6c7d-4e8f-a0b1-2c3d4e5f6a7b", "name": "Phase 2", "price": 140.00,
                                            "startsAt": "2026-09-21T00:00:00+02:00", "endsAt": "2026-09-27T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true, "sold": 0, "status": "UPCOMING" }
                                        ],
                                        "availableSeats": 37,
                                        "sections": [
                                          { "section": "A", "seatCount": 25 },
                                          { "section": "B", "seatCount": 25 }
                                        ]
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "A tier is not below the price, never closes, is already over, is badly formed, "
                            + "or names an id that is not this category's",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Not below the price", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "The price of \\"Phase 2\\" must be lower than the ticket price (160.00).",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Never closes", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "\\"Phase 2\\" needs an end date, a number of tickets, or both.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "End in the past", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "The end of \\"Phase 2\\" must be in the future.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Unreadable end", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "The end of \\"Phase 2\\" must be a date and time like 2026-09-08T23:59:59.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Start not before the end", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "The start of \\"Phase 2\\" must be before its end.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Unreadable start", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "The start of \\"Phase 2\\" must be a date and time like 2026-09-05T18:00:00.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Bad customer limit", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "tiers[2].maxPerCustomer": "Tier limit per customer must be at least 1" }
                                            }
                                            """),
                                    @ExampleObject(name = "Duplicate name", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Two price tiers are named \\"Phase 1\\". Give each tier its own name.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Not this category's tier", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Price tier 9f4b5a6c-7d8e-4f9a-b1c2-3d4e5f6a7b8c does not belong to this category.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Field validation", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "tiers[2].price": "Tier price must be greater than 0" }
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing/invalid JWT",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Invalid token", value = """
                                    { "code": "401 UNAUTHORIZED", "message": "Invalid token", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Not the owning EVENT_ORGANIZER / SUPER_ADMIN",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Forbidden", value = """
                                    { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Category not found",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Not found", value = """
                                    { "code": "404 NOT_FOUND", "message": "Seat category not found", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<CreateCategoryResponseDTO>> setPriceTiers(
            @Parameter(description = "Seat category UUID") @PathVariable UUID id,
            @Valid @RequestBody PriceTiersRequestDTO request,
            Authentication authentication,
            HttpServletRequest httpRequest
    ) {
        String requesterEmail = authentication.getName();
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        log.info("PUT /seat-categories/{}/price-tiers tiers={} requesterEmail={} isAdmin={}", id,
                request.getTiers() == null ? 0 : request.getTiers().size(), requesterEmail, isAdmin);
        CreateCategoryResponseDTO updated = categoryService.setPriceTiers(id, request, organizerUuid(authentication),
                requesterEmail, isAdmin, httpRequest.getHeader("Authorization"));
        return ResponseEntity.ok(ApiResult.ok("Price tiers set", updated));
    }

    @PutMapping("/{id}/add-ons")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN')")
    @Operation(summary = "Set the add-ons",
            description = "Replaces the category's add-ons (V12) with `addOns`, in the order to show them; `[]` "
                    + "removes them all. An add-on is an extra a buyer adds to each ticket, at most one per ticket, "
                    + "at its own `price` (0 or more). `maxQuantity` optionally limits how many may sell in all, "
                    + "and can never be more than the category's tickets. **Send the `id` of every add-on to keep**: "
                    + "it is updated in place and its sales stay counted against its limit; one without an id is "
                    + "new; a stored one left out stops selling (bookings keep it, with the name and price paid). "
                    + "Lowering a limit below what has sold just stops further sales. At most 10 per category. "
                    + "The event's organizer or a SUPER_ADMIN.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Add-ons set",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = CreateCategoryResponseDTO.class),
                            examples = @ExampleObject(name = "Add-ons set", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Add-ons set",
                                      "data": {
                                        "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "name": "VIP",
                                        "description": "Front-row seats",
                                        "price": 150.00,
                                        "currentPrice": 150.00,
                                        "currentTierName": null,
                                        "priceTiers": [],
                                        "addOns": [
                                          { "id": "a1b2c3d4-0e1f-4a2b-8c3d-4e5f6a7b8c01", "name": "Parking pass", "description": "One car, Lot B",
                                            "price": 5.00, "maxQuantity": 50, "sold": 12, "remaining": 38, "soldOut": false },
                                          { "id": "a1b2c3d4-0e1f-4a2b-8c3d-4e5f6a7b8c02", "name": "Meal voucher", "description": null,
                                            "price": 10.00, "maxQuantity": null, "sold": 30, "remaining": null, "soldOut": false }
                                        ],
                                        "availableSeats": 58,
                                        "sections": [ { "section": "A", "seatCount": 100 } ]
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "An add-on breaks a rule, or names an id that is not this category's",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Limit above the category's tickets", value = """
                                    { "code": "400 BAD_REQUEST", "message": "\"Parking pass\" can't be limited to more than this category's 100 tickets.", "data": null }
                                    """),
                            @ExampleObject(name = "Duplicate name", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Two add-ons can't have the same name: \"Parking pass\".", "data": null }
                                    """),
                            @ExampleObject(name = "Bad price", value = """
                                    { "code": "400 BAD_REQUEST", "message": "The price of \"Parking pass\" must be 0 or more, with at most 2 decimals.", "data": null }
                                    """),
                            @ExampleObject(name = "More than 10", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "addOns": "At most 10 add-ons per category." } }
                                    """)
                    })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Not this event's organizer or a SUPER_ADMIN",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "No such category",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "404 NOT_FOUND", "message": "Seat category not found", "data": null }
                            """)))
    })
    public ResponseEntity<ApiResult<CreateCategoryResponseDTO>> setAddOns(
            @Parameter(description = "Seat category UUID") @PathVariable UUID id,
            @Valid @RequestBody com.innbucks.seatservice.dto.AddOnsRequestDTO request,
            Authentication authentication,
            HttpServletRequest httpRequest
    ) {
        String requesterEmail = authentication.getName();
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        log.info("PUT /seat-categories/{}/add-ons addOns={} requesterEmail={} isAdmin={}", id,
                request.getAddOns() == null ? 0 : request.getAddOns().size(), requesterEmail, isAdmin);
        CreateCategoryResponseDTO updated = categoryService.setAddOns(id, request, organizerUuid(authentication),
                requesterEmail, isAdmin, httpRequest.getHeader("Authorization"));
        return ResponseEntity.ok(ApiResult.ok("Add-ons set", updated));
    }

    @PutMapping("/{id}/fares")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN')")
    @Operation(summary = "Set the fares",
            description = "Replaces the category's fare types (TIC-75) with `fares`, in the order to show them; "
                    + "`[]` removes them all. A fare is what a buyer picks for one ticket (`seats[i].fareType` on "
                    + "`POST /bookings`), sold on the category's own stock: CHILD, CONCESSION, DISABILITY or INFANT, "
                    + "each at most once. A paid fare is `FIXED` (`amount`, above 0 and below the category's "
                    + "`price`; a ticket costs the lower of it and the price tier on sale) or `PERCENT` (`percent` "
                    + "1 to 99 of the price after its tier). INFANT is an infant on a lap: always free, takes no seat "
                    + "or place, and carries no price fields. A ticket with no fare is the category's price. A "
                    + "change goes on the price history as FARES_CHANGED; sold tickets keep the fare and price they "
                    + "were sold at. The age limits for Child and Infant are the organizer's "
                    + "(`/event-organizer/fare-age-limits`, event-service). The event's organizer or a SUPER_ADMIN.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Fares set",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = CreateCategoryResponseDTO.class),
                            examples = @ExampleObject(name = "Fares set", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Fares set",
                                      "data": {
                                        "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "name": "Standard",
                                        "description": "Harare to Bulawayo",
                                        "price": 25.00,
                                        "currentPrice": 25.00,
                                        "currentTierName": null,
                                        "priceTiers": [],
                                        "addOns": [],
                                        "fares": [
                                          { "id": "c3d4e5f6-0a1b-4c2d-8e3f-4a5b6c7d8e01", "fareType": "CHILD", "name": "Child",
                                            "priceMode": "PERCENT", "amount": null, "percent": 50, "currentPrice": 12.50, "noPlace": false },
                                          { "id": "c3d4e5f6-0a1b-4c2d-8e3f-4a5b6c7d8e02", "fareType": "CONCESSION", "name": "Pensioner",
                                            "priceMode": "FIXED", "amount": 15.00, "percent": null, "currentPrice": 15.00, "noPlace": false },
                                          { "id": "c3d4e5f6-0a1b-4c2d-8e3f-4a5b6c7d8e03", "fareType": "INFANT", "name": "Infant on a lap",
                                            "priceMode": null, "amount": null, "percent": null, "currentPrice": 0.00, "noPlace": true }
                                        ],
                                        "availableSeats": 58,
                                        "sections": [ { "section": "A", "seatCount": 60 } ]
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "A fare breaks a rule",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Fixed fare not below the price", value = """
                                    { "code": "400 BAD_REQUEST", "message": "The price of \\"Pensioner\\" must be below this ticket type's price of 25.00.", "data": null }
                                    """),
                            @ExampleObject(name = "Percentage out of range", value = """
                                    { "code": "400 BAD_REQUEST", "message": "The percentage of \\"Child\\" must be 1 to 99.", "data": null }
                                    """),
                            @ExampleObject(name = "Infant with a price", value = """
                                    { "code": "400 BAD_REQUEST", "message": "An infant on a lap is free: leave out priceMode, amount and percent.", "data": null }
                                    """),
                            @ExampleObject(name = "Same type twice", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Fare CHILD is listed twice. A ticket type offers each fare at most once.", "data": null }
                                    """),
                            @ExampleObject(name = "Unknown type", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Unknown fareType \\"SENIOR\\". Use CHILD, CONCESSION, DISABILITY or INFANT.", "data": null }
                                    """),
                            @ExampleObject(name = "More than 4", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "fares": "At most 4 fares per category: one of each type." } }
                                    """)
                    })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Not this event's organizer or a SUPER_ADMIN",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "No such category",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "404 NOT_FOUND", "message": "Seat category not found", "data": null }
                            """)))
    })
    public ResponseEntity<ApiResult<CreateCategoryResponseDTO>> setFares(
            @Parameter(description = "Seat category UUID") @PathVariable UUID id,
            @Valid @RequestBody com.innbucks.seatservice.dto.FaresRequestDTO request,
            Authentication authentication,
            HttpServletRequest httpRequest
    ) {
        String requesterEmail = authentication.getName();
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        log.info("PUT /seat-categories/{}/fares fares={} requesterEmail={} isAdmin={}", id,
                request.getFares() == null ? 0 : request.getFares().size(), requesterEmail, isAdmin);
        CreateCategoryResponseDTO updated = categoryService.setFares(id, request, organizerUuid(authentication),
                requesterEmail, isAdmin, httpRequest.getHeader("Authorization"));
        return ResponseEntity.ok(ApiResult.ok("Fares set", updated));
    }

    @PutMapping("/{id}/zwg-price")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN')")
    @Operation(summary = "Set the own ZWG price",
            description = "Sets (or, with `zwgPrice: null`, removes) the ticket type's own ZWG price (TIC-180). It "
                    + "is used only when the event sells in ZWG at the organizer's own prices (`zwgPricing: "
                    + "OWN_PRICES` on the event, event-service). A ZWG booking then pays this price for a ticket at "
                    + "the full price; price tiers, fixed fares, add-ons and fixed promo discounts follow the same "
                    + "ratio to the USD price, rounded to whole ZiG (booking-service). Above 0, at most 2 decimals. "
                    + "A change goes on the price history as ZWG_PRICE_CHANGED; sold tickets keep what they were "
                    + "sold at. Not on `PUT /seat-categories/{id}`, so an older console never removes it on a "
                    + "rename. The event's organizer or a SUPER_ADMIN.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "ZWG price set",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = CreateCategoryResponseDTO.class),
                            examples = @ExampleObject(name = "ZWG price set", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "ZWG price set",
                                      "data": {
                                        "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "name": "General",
                                        "description": "Standing, general admission",
                                        "price": 10.00,
                                        "currentPrice": 10.00,
                                        "currentTierName": null,
                                        "priceTiers": [],
                                        "addOns": [],
                                        "fares": [],
                                        "availableSeats": 500,
                                        "sections": [ { "section": "GA", "seatCount": 500 } ],
                                        "zwgPrice": 300.00
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Not a usable ZWG price",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Zero or less", value = """
                                    { "code": "400 BAD_REQUEST", "message": "The ZWG price must be greater than 0.", "data": null }
                                    """),
                            @ExampleObject(name = "More than 2 decimals", value = """
                                    { "code": "400 BAD_REQUEST", "message": "The ZWG price can have at most 2 decimals.", "data": null }
                                    """)
                    })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Not this event's organizer or a SUPER_ADMIN",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "No such category",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "404 NOT_FOUND", "message": "Seat category not found", "data": null }
                            """)))
    })
    public ResponseEntity<ApiResult<CreateCategoryResponseDTO>> setZwgPrice(
            @Parameter(description = "Seat category UUID") @PathVariable UUID id,
            @RequestBody(required = false) com.innbucks.seatservice.dto.ZwgPriceRequestDTO request,
            Authentication authentication,
            HttpServletRequest httpRequest
    ) {
        String requesterEmail = authentication.getName();
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        log.info("PUT /seat-categories/{}/zwg-price set={} requesterEmail={} isAdmin={}", id,
                request != null && request.getZwgPrice() != null, requesterEmail, isAdmin);
        CreateCategoryResponseDTO updated = categoryService.setZwgPrice(id, request, organizerUuid(authentication),
                requesterEmail, isAdmin, httpRequest.getHeader("Authorization"));
        return ResponseEntity.ok(ApiResult.ok("ZWG price set", updated));
    }

    /**
     * S2S only: booking-service's hourly tier-ending reminder job. Off the
     * internet (gateway {@code seat-internal-deny}); the GET is permitAll in
     * SecurityConfig ({@code /seat-categories/**}), so this token check is the
     * authentication.
     */
    @GetMapping("/internal/price-tiers/ending")
    @Operation(summary = "Categories with a price tier ending soon (internal)",
            description = "The live categories that have a price tier ending in [from, to) (instants, e.g. "
                    + "2026-09-07T22:00:00Z; at most 7 days apart), each with its full price and every tier's "
                    + "terms, in the shape of GET /seat-categories/{id}. Requires X-Internal-Token. "
                    + "booking-service decides which tier is current from its own counts.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Categories",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(name = "Ending",
                            value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Categories retrieved successfully",
                                      "data": [
                                        {
                                          "seatCategoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "name": "VIP",
                                          "price": 150.00,
                                          "priceTiers": [
                                            { "id": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "name": "Early bird", "price": 100.00,
                                              "startsAt": null, "endsAt": "2026-09-08T21:59:59Z", "quantity": 100, "maxPerCustomer": 4, "refundsReopen": true }
                                          ],
                                          "totalSeats": 50,
                                          "availableSeats": 50
                                        }
                                      ]
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Bad window",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(name = "Bad window",
                            value = """
                                    { "code": "400 BAD_REQUEST", "message": "from and to must be instants, from before to, at most 7 days apart.", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing or wrong X-Internal-Token",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(name = "Unauthorized",
                            value = """
                                    { "code": "401 UNAUTHORIZED", "message": "Unauthorized", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<List<CategoryCapacityDTO>>> categoriesWithTiersEnding(
            @RequestParam("from") String from,
            @RequestParam("to") String to,
            @org.springframework.web.bind.annotation.RequestHeader(value = "X-Internal-Token", required = false)
            String token) {
        if (!internalTokenMatches(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Unauthorized"));
        }
        java.time.LocalDateTime fromUtc;
        java.time.LocalDateTime toUtc;
        try {
            fromUtc = java.time.OffsetDateTime.parse(from).withOffsetSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime();
            toUtc = java.time.OffsetDateTime.parse(to).withOffsetSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime();
        } catch (java.time.format.DateTimeParseException e) {
            fromUtc = null;
            toUtc = null;
        }
        if (fromUtc == null || !fromUtc.isBefore(toUtc) || fromUtc.plusDays(7).isBefore(toUtc)) {
            return ResponseEntity.badRequest().body(ApiResult.error(HttpStatus.BAD_REQUEST,
                    "from and to must be instants, from before to, at most 7 days apart."));
        }
        return ResponseEntity.ok(ApiResult.ok("Categories retrieved successfully",
                categoryService.categoriesWithTiersEnding(fromUtc, toUtc)));
    }

    private boolean internalTokenMatches(String token) {
        if (token == null || internalApiToken == null || internalApiToken.isBlank()) {
            return false;
        }
        return java.security.MessageDigest.isEqual(token.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                internalApiToken.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @GetMapping("/{id}/price-history")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN')")
    @Operation(summary = "Price history of a category",
            description = "Every change to the category's full price or its price tiers, newest first (at most "
                    + "200): CREATED (the price and tiers it was created with), PRICE_CHANGED (old and new full "
                    + "price) and TIERS_CHANGED (the tiers before and after, each with its terms as they were). "
                    + "`changedBy` is the organizer's uuid, or for a change InnBucks staff made, \"InnBucks\" to "
                    + "the organizer and the admin's email to SUPER_ADMIN. `changedByOrganizer` says whether the "
                    + "event's organizer made it (null when that cannot be said: no recorded author, or, for "
                    + "SUPER_ADMIN, the event could not be read). The record is append-only. "
                    + "Requires the owning EVENT_ORGANIZER or SUPER_ADMIN; a deleted category's history stays "
                    + "readable.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Price history, newest first",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Price history", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Price history retrieved successfully",
                                      "data": [
                                        {
                                          "id": "5c7e9a1b-2d3f-4b6c-8d0e-1f2a3b4c5d6e",
                                          "changeType": "TIERS_CHANGED",
                                          "oldPrice": null,
                                          "newPrice": null,
                                          "tiersBefore": [
                                            { "name": "Early bird", "price": 100.00, "startsAt": null,
                                              "endsAt": "2026-09-08T23:59:59+02:00", "quantity": 100, "maxPerCustomer": 4, "refundsReopen": true },
                                            { "name": "Phase 1", "price": 120.00, "startsAt": null,
                                              "endsAt": "2026-09-20T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true }
                                          ],
                                          "tiersAfter": [
                                            { "name": "Early bird", "price": 100.00, "startsAt": null,
                                              "endsAt": "2026-09-08T23:59:59+02:00", "quantity": 150, "maxPerCustomer": 4, "refundsReopen": false },
                                            { "name": "Phase 1", "price": 120.00, "startsAt": null,
                                              "endsAt": "2026-09-20T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true },
                                            { "name": "Phase 2", "price": 140.00, "startsAt": "2026-09-21T00:00:00+02:00",
                                              "endsAt": "2026-09-27T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true }
                                          ],
                                          "changedBy": "7a1c3e5f-2b4d-4f6a-8c0e-1a2b3c4d5e6f",
                                          "changedByOrganizer": true,
                                          "changedAt": "2026-09-03T09:30:00+02:00"
                                        },
                                        {
                                          "id": "4b6d8f0a-1c2e-4a5b-9c7d-0e1f2a3b4c5d",
                                          "changeType": "PRICE_CHANGED",
                                          "oldPrice": 150.00,
                                          "newPrice": 160.00,
                                          "tiersBefore": null,
                                          "tiersAfter": null,
                                          "changedBy": "InnBucks",
                                          "changedByOrganizer": false,
                                          "changedAt": "2026-09-02T10:15:00+02:00"
                                        },
                                        {
                                          "id": "3a5c7e9f-0b1d-4f2a-8b6c-9d0e1f2a3b4c",
                                          "changeType": "CREATED",
                                          "oldPrice": null,
                                          "newPrice": 150.00,
                                          "tiersBefore": null,
                                          "tiersAfter": [
                                            { "name": "Early bird", "price": 100.00, "startsAt": null,
                                              "endsAt": "2026-09-08T23:59:59+02:00", "quantity": 100, "maxPerCustomer": 4, "refundsReopen": true },
                                            { "name": "Phase 1", "price": 120.00, "startsAt": null,
                                              "endsAt": "2026-09-20T23:59:59+02:00", "quantity": null, "maxPerCustomer": null, "refundsReopen": true }
                                          ],
                                          "changedBy": "7a1c3e5f-2b4d-4f6a-8c0e-1a2b3c4d5e6f",
                                          "changedByOrganizer": true,
                                          "changedAt": "2026-08-25T08:00:00+02:00"
                                        }
                                      ]
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing/invalid JWT",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Invalid token", value = """
                                    { "code": "401 UNAUTHORIZED", "message": "Invalid token", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Not the owning EVENT_ORGANIZER / SUPER_ADMIN",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Forbidden", value = """
                                    { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Category not found",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Not found", value = """
                                    { "code": "404 NOT_FOUND", "message": "Seat category not found", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<List<PriceChangeDTO>>> getPriceHistory(
            @Parameter(description = "Seat category UUID") @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest
    ) {
        String requesterEmail = authentication.getName();
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        log.debug("GET /seat-categories/{}/price-history requesterEmail={} isAdmin={}", id, requesterEmail, isAdmin);
        List<PriceChangeDTO> history = categoryService.getPriceHistory(id, organizerUuid(authentication),
                requesterEmail, isAdmin, httpRequest.getHeader("Authorization"));
        return ResponseEntity.ok(ApiResult.ok("Price history retrieved successfully", history));
    }

    @GetMapping("/analytics")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN')")
    @Operation(
            summary = "Get event analytics",
            description = "Returns aggregated analytics for every seat category in an event: " +
                    "category metadata, per-status seat counts, paginated bookings + per-category revenue, " +
                    "and event-level rollup totals across all categories. " +
                    "Restricted to EVENT_ORGANIZER because the response includes customer emails. " +
                    "Tolerates booking-service downtime — `bookingServiceReachable=false` indicates " +
                    "the bookings sections reflect no-data, not zero-bookings. " +
                    "Pagination applies per-category: each category's `bookings.items` is sliced to " +
                    "the requested page; the aggregate counts/revenue stay computed across the full set. " +
                    "An infant on a lap is a booking record and takes no seat, so it is not in `seatStatusCounts`. " +
                    "`potentialRevenue` is every seat at the full price; `projectedRevenue` is what the " +
                    "category would take if every remaining ticket sold now: the tickets held or sold at the " +
                    "price they were booked at, plus the unsold ones at the price each would cost now (the " +
                    "open price tiers in order, e.g. 10 left at the early-bird price, then the full price). " +
                    "Null when booking-service could not be asked. " +
                    "Every revenue figure is in `currency` (USD) and counts only bookings paid in it; " +
                    "bookings paid in ZWG (TIC-180) are counted in the records but their revenue is only in " +
                    "`otherCurrencies`, never added to USD (so `projectedRevenue` leaves ZWG sales out)."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Analytics returned (empty categories list if event has none)",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = EventAnalyticsDTO.class),
                            examples = @ExampleObject(name = "Event analytics", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Event analytics retrieved successfully",
                                      "data": {
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "categoryCount": 2,
                                        "totals": {
                                          "totalSeats": 100,
                                          "availableSeats": 40,
                                          "lockedSeats": 5,
                                          "bookedSeats": 55,
                                          "totalBookings": 53,
                                          "pendingBookings": 3,
                                          "paidBookings": 47,
                                          "cancelledBookings": 3,
                                          "pendingRevenue": 260.00,
                                          "paidRevenue": 4140.00,
                                          "potentialRevenue": 8000.00,
                                          "projectedRevenue": 7800.00,
                                          "mostRecentBookingAt": "2026-05-02T15:45:00",
                                          "currency": "USD",
                                          "otherCurrencies": [
                                            { "currency": "ZWG", "pendingRecords": 0, "paidRecords": 2,
                                              "pendingRevenue": 0, "paidRevenue": 6080.00 }
                                          ]
                                        },
                                        "categories": [
                                          {
                                            "category": {
                                              "id": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                              "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                              "name": "VIP",
                                              "description": "Front rows",
                                              "price": 100.00,
                                              "totalSeats": 50,
                                              "cachedAvailableSeats": 12,
                                              "createdAt": "2026-04-25T08:00:00",
                                              "updatedAt": "2026-05-02T15:45:00"
                                            },
                                            "seatStatusCounts": { "total": 50, "available": 12, "locked": 3, "booked": 35 },
                                            "bookings": {
                                              "totalRecords": 38,
                                              "pendingRecords": 2,
                                              "paidRecords": 33,
                                              "cancelledRecords": 3,
                                              "pendingRevenue": 200.00,
                                              "paidRevenue": 3300.00,
                                              "potentialRevenue": 5000.00,
                                              "projectedRevenue": 4800.00,
                                              "mostRecentBookingAt": "2026-05-02T15:45:00",
                                              "currency": "USD",
                                              "otherCurrencies": [
                                                { "currency": "ZWG", "pendingRecords": 0, "paidRecords": 2,
                                                  "pendingRevenue": 0, "paidRevenue": 6080.00 }
                                              ],
                                              "pageNumber": 0,
                                              "pageSize": 20,
                                              "totalPages": 2,
                                              "items": [
                                                {
                                                  "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                  "userEmail": "alice@example.com",
                                                  "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                                  "status": "CONFIRMED",
                                                  "confirmationNumber": "INN-20260502-AB12CD",
                                                  "seatId": "11111111-2222-3333-4444-555555555555",
                                                  "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                                  "categoryName": "VIP",
                                                  "rowLabel": "A",
                                                  "seatNumber": 12,
                                                  "ticketNumber": "20260502-*****-**K2D",
                                                  "priceAtBooking": 100.00,
                                                  "bookedAt": "2026-05-02T15:45:00",
                                                  "updatedAt": "2026-05-02T15:45:00",
                                                  "expiresAt": null,
                                                  "currency": "USD"
                                                },
                                                {
                                                  "bookingId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                                  "userEmail": "bob@example.com",
                                                  "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                                  "status": "PENDING",
                                                  "confirmationNumber": "INN-20260502-EF34A9",
                                                  "seatId": "22222222-3333-4444-5555-666666666666",
                                                  "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                                  "categoryName": "VIP",
                                                  "rowLabel": "A",
                                                  "seatNumber": 13,
                                                  "ticketNumber": "20260502-*****-**C6R",
                                                  "priceAtBooking": 100.00,
                                                  "bookedAt": "2026-05-02T15:43:30",
                                                  "updatedAt": "2026-05-02T15:43:30",
                                                  "expiresAt": "2026-05-02T15:48:30",
                                                  "currency": "USD"
                                                }
                                              ]
                                            }
                                          },
                                          {
                                            "category": {
                                              "id": "9e2c5b4f-2d1f-4a28-8b1c-2e5c8a7b6d22",
                                              "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                              "name": "GA",
                                              "description": "General admission",
                                              "price": 60.00,
                                              "totalSeats": 50,
                                              "cachedAvailableSeats": 28,
                                              "createdAt": "2026-04-25T08:00:00",
                                              "updatedAt": "2026-05-02T14:00:00"
                                            },
                                            "seatStatusCounts": { "total": 50, "available": 28, "locked": 2, "booked": 20 },
                                            "bookings": {
                                              "totalRecords": 15,
                                              "pendingRecords": 1,
                                              "paidRecords": 14,
                                              "cancelledRecords": 0,
                                              "pendingRevenue": 60.00,
                                              "paidRevenue": 840.00,
                                              "potentialRevenue": 3000.00,
                                              "projectedRevenue": 3000.00,
                                              "mostRecentBookingAt": "2026-05-02T14:00:00",
                                              "currency": "USD",
                                              "otherCurrencies": [],
                                              "pageNumber": 0,
                                              "pageSize": 20,
                                              "totalPages": 1,
                                              "items": []
                                            }
                                          }
                                        ],
                                        "bookingServiceReachable": true,
                                        "fetchedAt": "2026-05-02T15:46:00"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated but not EVENT_ORGANIZER")
    })
    public ResponseEntity<ApiResult<EventAnalyticsDTO>> getEventAnalytics(
            @Parameter(description = "Event UUID") @RequestParam UUID eventId,
            @Parameter(description = "Zero-based page index for the per-category bookings list (default 0)")
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @Parameter(description = "Page size for the per-category bookings list (default 20, max 100)")
            @RequestParam(defaultValue = "20") @Min(1) @Max(MAX_PAGE_SIZE) int size,
            Authentication authentication,
            HttpServletRequest httpRequest
    ) {
        String requesterEmail = authentication.getName();
        UUID callerOrganizerUuid = organizerUuid(authentication);
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        log.info("GET /seat-categories/analytics eventId={} requesterEmail={} isAdmin={} page={} size={}",
                eventId, requesterEmail, isAdmin, page, size);
        String authHeader = httpRequest.getHeader(HttpHeaders.AUTHORIZATION);
        EventAnalyticsDTO analytics = analyticsService.getEventAnalytics(
                eventId, callerOrganizerUuid, requesterEmail, isAdmin, page, size, authHeader);
        return ResponseEntity.ok(ApiResult.ok("Event analytics retrieved successfully", analytics));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN')")
    @Operation(summary = "Delete category",
            description = "Soft-deletes a seat category. Requires EVENT_ORGANIZER role.\n\n"
                    + "**Refused with 409 while the category still has active (PENDING or CONFIRMED) "
                    + "bookings** — deleting it would strand every holder on a category the event no "
                    + "longer lists. CANCELLED bookings do not count, so a category whose sales were "
                    + "all refunded can be deleted.\n\n"
                    + "Changing the category's **price** is NOT restricted this way: a booking freezes "
                    + "`priceAtBooking` at purchase, so a reprice only sets what the next buyer pays.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Category deleted",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(name = "Category deleted", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Seat category deleted successfully",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated but not EVENT_ORGANIZER"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Category not found"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "Category still has active bookings, or a seating plan sells it "
                            + "(data.errorCode CATEGORY_ON_SEATING_PLAN: remove it from the plan first)",
                    content = @Content(
                            mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Has bookings", value = """
                                    {
                                      "code": "409 CONFLICT",
                                      "message": "'VIP' has 12 active bookings and cannot be deleted. Cancel or refund them first.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "On a seating plan", value = """
                                    {
                                      "code": "409 CONFLICT",
                                      "message": "'VIP' is sold on the event's seating plan. Remove it from the seating plan first.",
                                      "data": { "errorCode": "CATEGORY_ON_SEATING_PLAN" }
                                    }
                                    """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503",
                    description = "booking-service unreachable, so the bookings or the seating plan could not be "
                            + "checked. The delete is refused rather than assumed safe; retry unchanged. The plan check "
                            + "answers \"Cannot verify whether this category is on a seating plan right now. Please try "
                            + "again shortly.\"",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(name = "Cannot verify", value = """
                                    {
                                      "code": "503 SERVICE_UNAVAILABLE",
                                      "message": "Cannot verify whether this category has bookings right now. Please try again shortly.",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    public ResponseEntity<ApiResult<Void>> deleteCategory(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        String requesterEmail = authentication.getName();
        UUID callerOrganizerUuid = organizerUuid(authentication);
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        String authHeader = httpRequest.getHeader("Authorization");
        log.info("DELETE /seat-categories/{} requesterEmail={} isAdmin={}", id, requesterEmail, isAdmin);
        categoryService.deleteCategory(id, callerOrganizerUuid, requesterEmail, isAdmin, authHeader);
        return ResponseEntity.ok(ApiResult.ok("Seat category deleted successfully", null));
    }

    private static boolean hasRole(Authentication authentication, String role) {
        if (authentication == null) return false;
        return authentication.getAuthorities().stream()
                .anyMatch(a -> role.equals(a.getAuthority()));
    }

    private static UUID organizerUuid(Authentication authentication) {
        if (authentication == null) return null;
        return authentication.getDetails() instanceof JwtAuthDetails details
                ? details.organizerUuid()
                : null;
    }
}
