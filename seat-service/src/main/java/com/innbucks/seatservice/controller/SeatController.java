package com.innbucks.seatservice.controller;

import com.innbucks.seatservice.dto.ApiResult;
import com.innbucks.seatservice.dto.SeatLockResponseDTO;
import com.innbucks.seatservice.dto.SeatLookupResponseDTO;
import com.innbucks.seatservice.dto.SeatResponseDTO;
import com.innbucks.seatservice.service.SeatService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/seats")
@RequiredArgsConstructor
@Slf4j
@Validated  // makes @Min/@Max fire on the @RequestParam `limit` below
@Tag(name = "Seats", description = "Seat discovery, locking, confirmation, and release operations.")
public class SeatController {

    // Hard cap on the GET /seats/available `limit` sample size: it keeps the
    // response small and stops a hostile limit=999999 from forcing a large
    // random sort server-side.
    private static final int MAX_AVAILABLE_LIMIT = 1000;

    // TIC-183: both lists are public and used to return EVERY seat of a
    // category in one answer (a category may hold 500,000), so a few parallel
    // calls on a big category could run seat-service out of memory. They now
    // answer one page at a time: at most MAX_PAGE_SIZE seats, and no deeper
    // than MAX_PAGE (enough for the largest category we allow).
    static final int MAX_PAGE_SIZE = 1000;
    static final int MAX_PAGE = 499;

    private final SeatService seatService;

    @GetMapping
    @Operation(summary = "List seats by category", description = "Returns one page of the seats of a seat category, "
            + "in section, then seat number order. `size` is at most 1000 (default 1000) and `page` at most 499. "
            + "A page shorter than `size` is the last one. Tickets are sold by count or from the event's seating "
            + "plan, never from this list, so it does not show what has been sold. A newer category keeps no record "
            + "per seat: its seats are numbered from its sections, with ids that stay the same but can't be looked "
            + "up or held.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Seats returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = SeatResponseDTO.class),
                            examples = @ExampleObject(name = "Seats by category", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Seats retrieved successfully",
                                      "data": [
                                        {
                                          "id": "11111111-2222-3333-4444-555555555555",
                                          "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "categoryName": "VIP",
                                          "sectionLabel": "A",
                                          "seatNumber": 12,
                                          "status": "AVAILABLE"
                                        },
                                        {
                                          "id": "22222222-3333-4444-5555-666666666666",
                                          "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "categoryName": "VIP",
                                          "sectionLabel": "A",
                                          "seatNumber": 13,
                                          "status": "BOOKED"
                                        }
                                      ]
                                    }
                                    """)
                    )
            )
    })
    public ResponseEntity<ApiResult<List<SeatResponseDTO>>> getSeatsByCategory(
            @Parameter(description = "Seat category UUID") @RequestParam UUID categoryId,
            @Parameter(description = "Zero-based page (0.." + MAX_PAGE + "). Optional, default 0.")
            @RequestParam(defaultValue = "0") @Min(0) @Max(MAX_PAGE) int page,
            @Parameter(description = "Seats per page (1.." + MAX_PAGE_SIZE + "). Optional, default " + MAX_PAGE_SIZE + ".")
            @RequestParam(defaultValue = "" + MAX_PAGE_SIZE) @Min(1) @Max(MAX_PAGE_SIZE) int size
    ) {
        log.debug("GET /seats categoryId={} page={} size={}", categoryId, page, size);
        List<SeatResponseDTO> result = seatService.getSeatsByCategory(categoryId, page, size);
        return ResponseEntity.ok(ApiResult.ok("Seats retrieved successfully", result));
    }

    @GetMapping("/available")
    @Operation(summary = "List available seats", description = "Returns only the seats of a category whose own record "
            + "is AVAILABLE. Like `GET /seats`, it does not show what has been sold.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Available seats returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = SeatResponseDTO.class),
                            examples = @ExampleObject(name = "Available seats", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Available seats retrieved successfully",
                                      "data": [
                                        {
                                          "id": "11111111-2222-3333-4444-555555555555",
                                          "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "categoryName": "VIP",
                                          "sectionLabel": "A",
                                          "seatNumber": 14,
                                          "status": "AVAILABLE"
                                        },
                                        {
                                          "id": "22222222-3333-4444-5555-666666666666",
                                          "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "categoryName": "VIP",
                                          "sectionLabel": "A",
                                          "seatNumber": 15,
                                          "status": "AVAILABLE"
                                        }
                                      ]
                                    }
                                    """)
                    )
            )
    })
    public ResponseEntity<ApiResult<List<SeatResponseDTO>>> getAvailableSeats(
            @Parameter(description = "Seat category UUID") @RequestParam UUID categoryId,
            @Parameter(description = "Optional cap: return at most this many AVAILABLE seats (1.." + "1000), chosen "
                    + "at random where seats have records of their own. Omit to page through every available seat.")
            @RequestParam(required = false) @Min(1) @Max(MAX_AVAILABLE_LIMIT) Integer limit,
            @Parameter(description = "Without `limit`: zero-based page (0.." + MAX_PAGE + "). Optional, default 0.")
            @RequestParam(defaultValue = "0") @Min(0) @Max(MAX_PAGE) int page,
            @Parameter(description = "Without `limit`: seats per page (1.." + MAX_PAGE_SIZE + "). Optional, default "
                    + MAX_PAGE_SIZE + ".")
            @RequestParam(defaultValue = "" + MAX_PAGE_SIZE) @Min(1) @Max(MAX_PAGE_SIZE) int size
    ) {
        log.debug("GET /seats/available categoryId={} limit={} page={} size={}", categoryId, limit, page, size);
        List<SeatResponseDTO> result = (limit == null)
                ? seatService.getAvailableSeatsPage(categoryId, page, size)
                : seatService.getAvailableSeats(categoryId, limit);
        return ResponseEntity.ok(ApiResult.ok("Available seats retrieved successfully", result));
    }

    @GetMapping("/{id}/lookup")
    @Operation(summary = "Lookup seat details", description = "Returns full seat details including event, category, price, and status. Used by booking-service to resolve a seatId without trusting client-supplied data.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Seat details returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = SeatLookupResponseDTO.class),
                            examples = @ExampleObject(name = "Seat lookup", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Seat details retrieved successfully",
                                      "data": {
                                        "seatId": "11111111-2222-3333-4444-555555555555",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                        "categoryName": "VIP",
                                        "sectionLabel": "A",
                                        "seatNumber": 12,
                                        "price": 100.00,
                                        "status": "AVAILABLE"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Seat not found")
    })
    public ResponseEntity<ApiResult<SeatLookupResponseDTO>> lookupSeat(@PathVariable UUID id) {
        log.debug("GET /seats/{}/lookup", id);
        return ResponseEntity.ok(ApiResult.ok("Seat details retrieved successfully",
                seatService.lookupSeat(id)));
    }

    @PostMapping("/{id}/lock")
    // TIC-186: the per-seat hold predates seating plans; no client and no
    // sibling service calls it (booking sells seats from its own plan stock).
    // Open to any session, it let anyone mark legacy seats BOOKED.
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Lock seat", description = "Locks an available seat for the authenticated user for a short TTL window.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Seat locked",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = SeatLockResponseDTO.class),
                            examples = @ExampleObject(name = "Seat locked", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Seat locked successfully",
                                      "data": {
                                        "seatId": "11111111-2222-3333-4444-555555555555",
                                        "sectionLabel": "A",
                                        "seatNumber": 12,
                                        "categoryName": "VIP",
                                        "status": "LOCKED",
                                        "message": "Seat locked successfully",
                                        "expiresInSeconds": 600
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Not SUPER_ADMIN (TIC-186): the legacy per-seat hold is closed to every other session"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Seat not found or unavailable")
    })
    public ResponseEntity<ApiResult<SeatLockResponseDTO>> lockSeat(
            @PathVariable UUID id,
            Authentication authentication
    ) {
        String userEmail = authentication.getName();
        log.info("POST /seats/{}/lock userEmail={}", id, userEmail);
        return ResponseEntity.ok(ApiResult.ok("Seat locked successfully",
                seatService.lockSeat(id, userEmail)));
    }

    @PostMapping("/{id}/confirm")
    // TIC-186: the per-seat hold predates seating plans; no client and no
    // sibling service calls it (booking sells seats from its own plan stock).
    // Open to any session, it let anyone mark legacy seats BOOKED.
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Confirm seat", description = "Confirms a locked seat after successful payment.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Seat confirmed",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = SeatResponseDTO.class),
                            examples = @ExampleObject(name = "Seat confirmed", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Seat confirmed successfully",
                                      "data": {
                                        "id": "11111111-2222-3333-4444-555555555555",
                                        "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                        "categoryName": "VIP",
                                        "sectionLabel": "A",
                                        "seatNumber": 12,
                                        "status": "BOOKED"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Not SUPER_ADMIN (TIC-186): the legacy per-seat hold is closed to every other session"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Lock expired or belongs to another user")
    })
    public ResponseEntity<ApiResult<SeatResponseDTO>> confirmSeat(
            @PathVariable UUID id,
            Authentication authentication
    ) {
        String userEmail = authentication.getName();
        log.info("POST /seats/{}/confirm userEmail={}", id, userEmail);
        return ResponseEntity.ok(ApiResult.ok("Seat confirmed successfully",
                seatService.confirmSeat(id, userEmail)));
    }

    @PostMapping("/{id}/release")
    // TIC-186: the per-seat hold predates seating plans; no client and no
    // sibling service calls it (booking sells seats from its own plan stock).
    // Open to any session, it let anyone mark legacy seats BOOKED.
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Release seat lock", description = "Releases a seat lock owned by the authenticated user.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Seat released",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(name = "Seat released", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Seat released successfully",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Not SUPER_ADMIN (TIC-186): the legacy per-seat hold is closed to every other session"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Seat not found or lock belongs to another user")
    })
    public ResponseEntity<ApiResult<Void>> releaseSeat(
            @PathVariable UUID id,
            Authentication authentication
    ) {
        String userEmail = authentication.getName();
        log.info("POST /seats/{}/release userEmail={}", id, userEmail);
        seatService.releaseSeat(id, userEmail);
        return ResponseEntity.ok(ApiResult.ok("Seat released successfully", null));
    }
}
