package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.config.MarketTimeZone;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.EventLookupDTO;
import com.innbucks.bookingservice.dto.scan.EventScanStatsDTO;
import com.innbucks.bookingservice.dto.scan.PageResponse;
import com.innbucks.bookingservice.dto.scan.ScanAttemptDTO;
import com.innbucks.bookingservice.dto.scan.ScannerStatsDTO;
import com.innbucks.bookingservice.dto.scan.TeamStatsResponseDTO;
import com.innbucks.bookingservice.exception.BadRequestException;
import com.innbucks.bookingservice.exception.NotFoundException;
import com.innbucks.bookingservice.security.AuthenticatedCaller;
import com.innbucks.bookingservice.security.JwtAuthDetails;
import com.innbucks.bookingservice.service.ScanReportService;
import com.innbucks.bookingservice.service.TicketScanService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/**
 * Per-scanner ticket-scan reporting for the organizer's gate dashboard. A
 * scanner is the organizer themselves or a gate scanner on the InnBucks super
 * app (the organizer-created TEAM_MEMBER accounts are retired; rows they wrote
 * before that stay and are reported like any other scanner's).
 *
 * <p>Backs every endpoint on top of the {@code scan_attempts} audit log
 * (one row per scan attempt regardless of outcome — see
 * {@link com.innbucks.bookingservice.service.TicketScanService#scan}).
 *
 * <p>Two scopes are exposed:
 *
 * <ul>
 *   <li>{@code /scans/me*} — the calling user's own scan history and
 *       outcome stats. EVENT_ORGANIZER or a super-app scanner (CUSTOMER)
 *       may call.</li>
 *   <li>{@code /scans/events/{eventId}*} and {@code /scans/team-stats} —
 *       organizer views. Per-event endpoints verify the caller owns
 *       the event (organizerUuid == event.tenantUserUuid) before reading;
 *       team-stats scopes by the caller's own organizerUuid. SUPER_ADMIN
 *       may call all three: ownership is bypassed and team-stats goes
 *       fleet-wide (null organizer scope).</li>
 * </ul>
 *
 * <p><b>Window semantics (read this before integrating).</b> Two things are
 * done server-side so no client needs timezone logic of its own:
 *
 * <ul>
 *   <li>{@code to} is OPTIONAL. Omit it for a live view and the window runs up
 *       to the instant the request is handled.</li>
 *   <li>A supplied {@code to} is rounded up to the end of its market-local day.
 *       A screen that computes "now" once at mount and re-sends it forever
 *       would otherwise pin the window to page-load time and never show a scan
 *       made a minute later — the bug this behaviour exists to prevent. A
 *       bound on a past day still ends on that day, so historical windows keep
 *       their meaning.</li>
 * </ul>
 *
 * <p><b>Timestamps go out at the market offset</b>
 * ({@code 2026-09-09T08:10:22+02:00}), not with a {@code Z}. Same instant,
 * explicit offset, but the wall clock a client prints verbatim is the one the
 * operator was standing in. Responses are {@code Cache-Control: no-store}.
 *
 * <p>Fraud-signals view (/scans/fraud) is deferred to a follow-up PR.
 */
@RestController
@RequestMapping("/scans")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Ticket Scan Reports",
     description = "Per-scanner and per-event scan-attempt reporting for the organizer dashboard. "
                 + "`to` is optional (omit for 'up to now') and, when supplied, is widened to the end of "
                 + "its market-local day. Timestamps are returned at the cell's market offset, not UTC.")
@SecurityRequirement(name = "bearerAuth")
public class ScanReportController {

    /** Hard cap on page size — prevents the FE from accidentally pulling the
     *  table in one shot and matches the canonical cap on
     *  {@link OrganizerReportController}'s CSV export window. */
    private static final int MAX_PAGE_SIZE = 100;
    private static final int DEFAULT_PAGE_SIZE = 20;

    /** Scan reports are a live operational view and must never be served from
     *  an intermediary's copy. These responses previously carried NO cache
     *  header at all, which leaves Cloudflare, a corporate proxy or the
     *  browser's own heuristic freshness free to invent one — so an operator
     *  could be shown a cached report and reasonably conclude the gate had
     *  stopped recording. Matches {@code BookingController}'s posture on the
     *  other operator-facing reads. */
    private static final CacheControl NO_STORE = CacheControl.noStore();

    private final ScanReportService scanReportService;
    private final MarketTimeZone marketTimeZone;
    /** ObjectProvider so unit-tests that instantiate the controller via {@code new}
     *  don't have to wire a real EventServiceClient — the per-event endpoints
     *  explicitly check for an available client before delegating. */
    private final ObjectProvider<EventServiceClient> eventClientProvider;

    /** Shared secret presented on event-service's internal lookup (the public
     *  by-id endpoint strips tenantUserUuid for anonymous callers, which a
     *  server-side call is). Same value as INTERNAL_API_TOKEN on the
     *  event-service end of the wire. Field (not constructor) injection so
     *  {@code new}-instantiated unit tests need not supply it. */
    @org.springframework.beans.factory.annotation.Value("${innbucks.internal-api-token:}")
    private String eventInternalToken;

    @GetMapping("/me")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','CUSTOMER','GATE_SCANNER')")
    @Operation(summary = "List my scan attempts",
            description = "Returns the calling user's own scan attempts in the [from, to] window, " +
                          "newest first. Page size capped at " + MAX_PAGE_SIZE + ". `to` is optional — omit it for "
                        + "'up to now'; a supplied value is widened to the end of its market-local day. "
                        + "`eventId` narrows it to one event; with `eventId`, `from` may be omitted for the "
                        + "whole event. Open to super-app gate scanners (CUSTOMER): only the caller's own "
                        + "attempts are ever returned, so it needs no team check. A super-app scanner's rows "
                        + "carry no `scannerEmail`.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Page of scan attempts",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Scan attempts retrieved",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "9b1f3c2e-6a47-4f7c-9d2b-1d6f0a1e5b91",
                                            "attemptedAt": "2026-06-19T21:42:11+02:00",
                                            "outcome": "ALLOWED",
                                            "ticketNumber": "20260619-*****-**Z2B",
                                            "bookingItemId": "f1c0d2e3-2345-6789-abcd-ef0123456789",
                                            "bookingId": "8d2c3e4a-1f5b-46a7-8c9d-0e1f2a3b4c5d",
                                            "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "scannerEmail": "tariro@harare-arena.co.zw",
                                            "scannerDisplayName": "Tariro Chikomo",
                                            "scannerUserUuid": "7e9a1c2b-4d5f-46a7-89b0-1c2d3e4f5a6b"
                                          }
                                        ],
                                        "page": 0,
                                        "size": 20,
                                        "totalElements": 412,
                                        "totalPages": 21
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "'from' missing (without eventId) or after 'to', 'to' without 'from', "
                            + "page<0, or size out of range",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "400 BAD_REQUEST", "message": "'from' (2026-06-30T00:00:00Z) must not be after 'to' (2026-06-01T00:00:00Z).", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing or invalid bearer token",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "401 UNAUTHORIZED", "message": "Invalid token", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Caller is neither EVENT_ORGANIZER nor CUSTOMER (a token carrying only "
                            + "the retired TEAM_MEMBER role included)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<PageResponse<ScanAttemptDTO>>> myScans(
            Authentication authentication,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) UUID eventId) {
        UUID scannerUserUuid = requireScannerUserUuid(authentication);
        validatePage(page, size);
        if (eventId != null) {
            if (from != null) {
                to = resolveTo(from, to);
            } else if (to != null) {
                throw new BadRequestException("'from' is required when 'to' is given.");
            }
            log.debug("GET /scans/me scanner={} eventId={} from={} to={} page={} size={}",
                    scannerUserUuid, eventId, from, to, page, size);
            return ResponseEntity.ok().cacheControl(NO_STORE).body(ApiResult.ok("Scan attempts retrieved",
                    forCaller(authentication,
                            scanReportService.listMyScansAtEvent(scannerUserUuid, eventId, from, to, page, size))));
        }
        to = resolveTo(from, to);
        log.debug("GET /scans/me scanner={} from={} to={} page={} size={}",
                scannerUserUuid, from, to, page, size);
        return ResponseEntity.ok().cacheControl(NO_STORE).body(ApiResult.ok("Scan attempts retrieved",
                forCaller(authentication, scanReportService.listMyScans(scannerUserUuid, from, to, page, size))));
    }

    /**
     * A super-app scanner's rows carry no {@code bookingId}. Such a scanner is
     * anyone whose number an organizer added, and a booking id names every
     * ticket of a booking, including other events' tickets they scanned and
     * were refused. The organizer keeps it.
     */
    private static PageResponse<ScanAttemptDTO> forCaller(Authentication authentication,
                                                         PageResponse<ScanAttemptDTO> rows) {
        if (rows == null || rows.content() == null || !TicketScanService.isSuperAppScanner(authentication)) {
            return rows;
        }
        return new PageResponse<>(rows.content().stream()
                .map(r -> new ScanAttemptDTO(r.id(), r.attemptedAt(), r.outcome(), r.ticketNumber(),
                        r.bookingItemId(), null, r.eventId(), r.scannerEmail(), r.scannerDisplayName(),
                        r.scannerUserUuid()))
                .toList(), rows.page(), rows.size(), rows.totalElements(), rows.totalPages());
    }

    @GetMapping("/me/stats")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','CUSTOMER','GATE_SCANNER')")
    @Operation(summary = "My scan-outcome stats",
            description = "Outcome breakdown (ALLOWED, ALREADY_REDEEMED, etc.) for the calling user " +
                          "over the [from, to] window. Every Outcome enum value is present in the response " +
                          "(zero-filled for outcomes the scanner didn't see). `to` is optional — omit it " +
                          "for 'up to now'; a supplied value is widened to the end of its market-local day. " +
                          "`eventId` narrows it to one event (echoed back as `eventId`); with `eventId`, " +
                          "`from` may be omitted for the whole event, and `from`/`to` are then null. " +
                          "Open to super-app gate scanners (CUSTOMER), whose stats carry no `scannerEmail` " +
                          "and the name the organizer typed for them.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Stats computed",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Window", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Scanner stats retrieved",
                                      "data": {
                                        "scannerUserUuid": "7e9a1c2b-4d5f-46a7-89b0-1c2d3e4f5a6b",
                                        "scannerEmail": "tariro@harare-arena.co.zw",
                                        "scannerDisplayName": "Tariro Chikomo",
                                        "from": "2026-06-01T02:00:00+02:00",
                                        "to": "2026-06-30T23:59:59.999999999+02:00",
                                        "total": 412,
                                        "byOutcome": {
                                          "ALLOWED": 380,
                                          "ALREADY_REDEEMED": 24,
                                          "WRONG_ORGANIZER": 2,
                                          "NOT_ASSIGNED_TO_EVENT": 0,
                                          "TICKET_NOT_FOUND": 6,
                                          "BOOKING_NOT_CONFIRMED": 0
                                        }
                                      }
                                    }
                                    """),
                                    @ExampleObject(name = "One event (super-app scanner)", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Scanner stats retrieved",
                                      "data": {
                                        "scannerUserUuid": "5b2e8f10-3c4d-4e5f-8a9b-0c1d2e3f4a5b",
                                        "scannerEmail": null,
                                        "scannerDisplayName": "Rudo Sibanda",
                                        "from": null,
                                        "to": null,
                                        "total": 57,
                                        "byOutcome": {
                                          "ALLOWED": 51,
                                          "ALREADY_REDEEMED": 3,
                                          "WRONG_ORGANIZER": 0,
                                          "NOT_ASSIGNED_TO_EVENT": 0,
                                          "TICKET_NOT_FOUND": 1,
                                          "BOOKING_NOT_CONFIRMED": 0,
                                          "WRONG_EVENT_DAY": 0,
                                          "WRONG_EVENT": 2,
                                          "WRONG_GATE": 0
                                        },
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6"
                                      }
                                    }
                                    """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "'from' missing (without eventId) or after 'to', or 'to' without 'from'",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "400 BAD_REQUEST", "message": "'from' (2026-06-30T00:00:00Z) must not be after 'to' (2026-06-01T00:00:00Z).", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing or invalid bearer token",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "401 UNAUTHORIZED", "message": "Invalid token", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Caller is neither EVENT_ORGANIZER nor CUSTOMER (a token carrying only "
                            + "the retired TEAM_MEMBER role included)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<ScannerStatsDTO>> myStats(
            Authentication authentication,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) UUID eventId) {
        UUID scannerUserUuid = requireScannerUserUuid(authentication);
        // A super-app session's subject is a phone or a customer email, and it
        // carries no name: neither is the scanner's identity at the gate. The
        // service reads the name the organizer typed off their latest scan.
        boolean superApp = TicketScanService.isSuperAppScanner(authentication);
        String email = superApp ? null : authentication.getName();
        String displayName = superApp ? null : resolveDisplayName(authentication);
        if (eventId != null) {
            if (from != null) {
                to = resolveTo(from, to);
            } else if (to != null) {
                throw new BadRequestException("'from' is required when 'to' is given.");
            }
            log.debug("GET /scans/me/stats scanner={} eventId={} from={} to={}", scannerUserUuid, eventId, from, to);
            return ResponseEntity.ok().cacheControl(NO_STORE).body(ApiResult.ok("Scanner stats retrieved",
                    scanReportService.myStatsAtEvent(scannerUserUuid, email, displayName, eventId, from, to)));
        }
        to = resolveTo(from, to);
        log.debug("GET /scans/me/stats scanner={} from={} to={}", scannerUserUuid, from, to);
        return ResponseEntity.ok().cacheControl(NO_STORE).body(ApiResult.ok("Scanner stats retrieved",
                scanReportService.myStats(scannerUserUuid, email, displayName, from, to)));
    }

    @GetMapping("/events/{eventId}")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_OFFICER','PRODUCT_MANAGER')")
    @Operation(summary = "List scan attempts for an event",
            description = "Returns every scan attempt for the named event in the [from, to] window, " +
                          "newest first. The caller must OWN the event (organizerUuid match).")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Page of scan attempts",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Event scan attempts retrieved",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "9b1f3c2e-6a47-4f7c-9d2b-1d6f0a1e5b91",
                                            "attemptedAt": "2026-06-19T21:42:11+02:00",
                                            "outcome": "ALLOWED",
                                            "ticketNumber": "20260619-*****-**Z2B",
                                            "bookingItemId": "f1c0d2e3-2345-6789-abcd-ef0123456789",
                                            "bookingId": "8d2c3e4a-1f5b-46a7-8c9d-0e1f2a3b4c5d",
                                            "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "scannerEmail": "tariro@harare-arena.co.zw",
                                            "scannerDisplayName": "Tariro Chikomo",
                                            "scannerUserUuid": "7e9a1c2b-4d5f-46a7-89b0-1c2d3e4f5a6b"
                                          }
                                        ],
                                        "page": 0,
                                        "size": 20,
                                        "totalElements": 1827,
                                        "totalPages": 92
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Bad range or page params",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "400 BAD_REQUEST", "message": "'size' must be between 1 and 100.", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Caller does not own this event (or holds neither EVENT_ORGANIZER nor SUPER_ADMIN)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "You do not own this event", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Event not found in event-service",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "404 NOT_FOUND", "message": "Event not found", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<PageResponse<ScanAttemptDTO>>> eventScans(
            Authentication authentication,
            @PathVariable UUID eventId,
            @RequestParam Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        // SUPER_ADMIN sees every event's scans (no organizer claim on an
        // admin token, so the ownership check is bypassed, not just passed).
        boolean admin = isPlatformStaff(authentication);
        UUID organizerUuid = admin ? null : requireOrganizer(authentication);
        to = resolveTo(from, to);
        validatePage(page, size);
        if (!admin) {
            requireEventOwnership(eventId, organizerUuid);
        }
        log.debug("GET /scans/events/{} organizer={} admin={} from={} to={} page={} size={}",
                eventId, organizerUuid, admin, from, to, page, size);
        return ResponseEntity.ok().cacheControl(NO_STORE).body(ApiResult.ok("Event scan attempts retrieved",
                scanReportService.listEventScans(eventId, from, to, page, size)));
    }

    @GetMapping("/events/{eventId}/stats")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_OFFICER','PRODUCT_MANAGER')")
    @Operation(summary = "Outcome stats for an event",
            description = "Outcome breakdown for the named event over the [from, to] window. " +
                          "Every Outcome enum value is present in the response (zero-filled).")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Stats computed",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Event scan stats retrieved",
                                      "data": {
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "from": "2026-06-19T19:00:00+02:00",
                                        "to": "2026-06-20T23:59:59.999999999+02:00",
                                        "total": 1827,
                                        "byOutcome": {
                                          "ALLOWED": 1742,
                                          "ALREADY_REDEEMED": 63,
                                          "WRONG_ORGANIZER": 4,
                                          "NOT_ASSIGNED_TO_EVENT": 1,
                                          "TICKET_NOT_FOUND": 17,
                                          "BOOKING_NOT_CONFIRMED": 0
                                        }
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "'from' after 'to'",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "400 BAD_REQUEST", "message": "'from' (2026-06-30T00:00:00Z) must not be after 'to' (2026-06-01T00:00:00Z).", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Caller does not own this event",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "You do not own this event", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Event not found in event-service",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "404 NOT_FOUND", "message": "Event not found", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<EventScanStatsDTO>> eventStats(
            Authentication authentication,
            @PathVariable UUID eventId,
            @RequestParam Instant from,
            @RequestParam(required = false) Instant to) {
        boolean admin = isPlatformStaff(authentication);
        UUID organizerUuid = admin ? null : requireOrganizer(authentication);
        to = resolveTo(from, to);
        if (!admin) {
            requireEventOwnership(eventId, organizerUuid);
        }
        log.debug("GET /scans/events/{}/stats organizer={} admin={} from={} to={}",
                eventId, organizerUuid, admin, from, to);
        return ResponseEntity.ok().cacheControl(NO_STORE).body(ApiResult.ok("Event scan stats retrieved",
                scanReportService.eventStats(eventId, from, to)));
    }

    @GetMapping("/team-stats")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_OFFICER','PRODUCT_MANAGER')")
    @Operation(summary = "Team scan-outcome leaderboard",
            description = "Per-scanner outcome breakdown for everyone who scanned for the calling " +
                          "organizer over the [from, to] window: the organizer themselves and their " +
                          "super-app gate scanners. `members` are ordered by total scans DESC.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Leaderboard computed",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Team scan stats retrieved",
                                      "data": {
                                        "from": "2026-06-19T19:00:00+02:00",
                                        "to": "2026-06-20T23:59:59.999999999+02:00",
                                        "members": [
                                          {
                                            "scannerUserUuid": "7e9a1c2b-4d5f-46a7-89b0-1c2d3e4f5a6b",
                                            "scannerEmail": "tariro@harare-arena.co.zw",
                                            "scannerDisplayName": "Tariro Chikomo",
                                            "total": 412,
                                            "byOutcome": {
                                              "ALLOWED": 380,
                                              "ALREADY_REDEEMED": 24,
                                              "WRONG_ORGANIZER": 2,
                                              "NOT_ASSIGNED_TO_EVENT": 0,
                                              "TICKET_NOT_FOUND": 6,
                                              "BOOKING_NOT_CONFIRMED": 0
                                            }
                                          },
                                          {
                                            "scannerUserUuid": "1c2d3e4f-5a6b-47c8-89d0-2e3f4a5b6c7d",
                                            "scannerEmail": "rufaro@harare-arena.co.zw",
                                            "scannerDisplayName": "Rufaro Moyo",
                                            "total": 287,
                                            "byOutcome": {
                                              "ALLOWED": 270,
                                              "ALREADY_REDEEMED": 12,
                                              "WRONG_ORGANIZER": 1,
                                              "NOT_ASSIGNED_TO_EVENT": 0,
                                              "TICKET_NOT_FOUND": 4,
                                              "BOOKING_NOT_CONFIRMED": 0
                                            }
                                          }
                                        ]
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "'from' after 'to'",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "400 BAD_REQUEST", "message": "'from' (2026-06-30T00:00:00Z) must not be after 'to' (2026-06-01T00:00:00Z).", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Caller holds neither EVENT_ORGANIZER nor SUPER_ADMIN",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<TeamStatsResponseDTO>> teamStats(
            Authentication authentication,
            @RequestParam Instant from,
            @RequestParam(required = false) Instant to) {
        // SUPER_ADMIN: null scope = every organizer's scanners fleet-wide.
        UUID organizerUuid = isPlatformStaff(authentication) ? null : requireOrganizer(authentication);
        to = resolveTo(from, to);
        log.debug("GET /scans/team-stats organizer={} from={} to={}", organizerUuid, from, to);
        return ResponseEntity.ok().cacheControl(NO_STORE).body(ApiResult.ok("Team scan stats retrieved",
                scanReportService.teamStats(organizerUuid, from, to)));
    }

    // -----------------------------------------------------------------
    // Validation + identity helpers — small enough to keep in-controller.
    // -----------------------------------------------------------------

    /**
     * Validates the window and returns the upper bound this request will
     * actually query, which is deliberately NOT always the one that was sent.
     *
     * <p><b>Why widen it.</b> The bound is applied with a closed
     * {@code BETWEEN :from AND :to}, and a dashboard naturally computes "now"
     * once — when its screen mounts — and then re-sends that same value on
     * every refresh. The window is therefore pinned to the moment the operator
     * opened the page, and a scan performed a minute later is
     * {@code > to} and never appears no matter how many times they refresh.
     * That reads as "the report is stale" when the row was committed correctly
     * all along.
     *
     * <p>So a supplied {@code to} is rounded up to the end of its own
     * <em>market-local</em> day. This is safe rather than a guess: a scan
     * attempt is stamped {@code Instant.now()} as it happens and can never be
     * recorded in the future, so extending the bound can only admit rows that
     * have genuinely already occurred — never invented ones. And it is not a
     * blanket "always use now": a bound on a past day still ends on that past
     * day, so a deliberately historical window ("what happened on the 3rd")
     * keeps its exact meaning.
     *
     * <p>Known edge: an operator whose screen has been open since before
     * midnight sends a {@code to} on yesterday's local day, so scans after
     * midnight fall outside it until the range is re-picked. Omitting
     * {@code to} avoids that entirely — see below.
     *
     * <p><b>Omitting it.</b> {@code to} is optional; leaving it off means "up
     * to this instant", evaluated per request, which is the correct thing for
     * any live view and immune to both problems above.
     */
    private Instant resolveTo(Instant from, Instant to) {
        if (from == null) {
            throw new BadRequestException("'from' is required.");
        }
        if (to != null && from.isAfter(to)) {
            throw new BadRequestException("'from' (" + from + ") must not be after 'to' (" + to + ").");
        }
        Instant resolved = to == null ? Instant.now() : marketTimeZone.endOfLocalDay(to);
        if (from.isAfter(resolved)) {
            // Only reachable when 'to' was omitted and 'from' is in the future.
            throw new BadRequestException("'from' (" + from + ") must not be in the future.");
        }
        return resolved;
    }

    private static void validatePage(int page, int size) {
        if (page < 0) {
            throw new BadRequestException("'page' must be >= 0.");
        }
        if (size <= 0 || size > MAX_PAGE_SIZE) {
            throw new BadRequestException("'size' must be between 1 and " + MAX_PAGE_SIZE + ".");
        }
    }

    /** Every EVENT_ORGANIZER and CUSTOMER token minted post-V20 carries the
     *  userUuid claim. A legacy token without it can't be scoped to a specific
     *  scanner — fail closed with a clear 400 so the FE re-prompts a login. */
    private static UUID requireScannerUserUuid(Authentication authentication) {
        UUID userUuid = AuthenticatedCaller.userUuid(authentication);
        if (userUuid == null) {
            throw new BadRequestException(
                    "Your session is missing user identity. Please sign out and log in again.");
        }
        return userUuid;
    }

    /** Mirror of {@link OrganizerReportController#requireOrganizer}. A legacy
     *  EVENT_ORGANIZER token without the organizerUuid claim must NOT silently
     *  scope to null and return another organizer's (or empty) data. */
    /** Platform-wide READ scope: SUPER_ADMIN, PRODUCT_OFFICER, PRODUCT_MANAGER.
     *  Renamed from isSuperAdmin when the reporting roles were added — the old
     *  name would now be a lie, and a lying predicate is how a reporting role
     *  ends up gating something it must not. */
    private static boolean isPlatformStaff(Authentication authentication) {
        return AuthenticatedCaller.isPlatformStaff(authentication);
    }

    private static UUID requireOrganizer(Authentication authentication) {
        UUID organizerUuid = AuthenticatedCaller.organizerUuid(authentication);
        if (organizerUuid == null) {
            throw new BadRequestException(
                    "Your session is missing organizer identity. Please sign out and log in again.");
        }
        return organizerUuid;
    }

    /**
     * Resolve the human display name for the calling scanner. Mirrors the
     * fall-back ladder in {@link TicketScanController#resolveScannerDisplayName}
     * so the value shown in the /me/stats response matches the value that
     * lands in {@code booking_items.redeemed_by_name} when the same user scans.
     */
    private static String resolveDisplayName(Authentication authentication) {
        if (authentication == null) return null;
        if (authentication.getDetails() instanceof JwtAuthDetails d) {
            String first = d.firstName();
            String last = d.lastName();
            boolean hasFirst = first != null && !first.isBlank();
            boolean hasLast = last != null && !last.isBlank();
            if (hasFirst && hasLast) return first + " " + last;
            if (hasFirst) return first;
            if (hasLast) return last;
        }
        return authentication.getName();
    }

    /**
     * Per-event endpoints must reject a caller who doesn't own the event,
     * even if they have EVENT_ORGANIZER role globally. Same authorization
     * model as {@code BookingService.requireEventOwnership}, kept local to
     * the controller so this surface doesn't have to reach into BookingService.
     *
     * <p>Failure modes:
     * <ul>
     *   <li>EventServiceClient unavailable -> 403 (can't verify ownership,
     *       fail closed — same rule the BookingService uses).</li>
     *   <li>Event not found -> 404 (the FE knows the eventId is stale).</li>
     *   <li>Owner uuid doesn't match -> 403 with an explicit message.</li>
     * </ul>
     */
    private void requireEventOwnership(UUID eventId, UUID requesterOrganizerUuid) {
        EventServiceClient client = eventClientProvider == null
                ? null : eventClientProvider.getIfAvailable();
        if (client == null) {
            log.warn("event-service client unavailable; refusing scan reports for eventId={}", eventId);
            throw new AccessDeniedException("Cannot verify event ownership");
        }
        EventLookupDTO data;
        try {
            // Internal variant — the public endpoint strips tenantUserUuid for
            // anonymous (= server-side) callers, which made this check always
            // see null and 403 every organizer.
            ApiResult<EventLookupDTO> lookup = client.getEventInternal(eventId, eventInternalToken);
            data = lookup == null ? null : lookup.getData();
        } catch (Exception e) {
            log.warn("Event ownership lookup failed eventId={} cause={}", eventId, e.toString());
            throw new AccessDeniedException("Cannot verify event ownership");
        }
        if (data == null) {
            throw new NotFoundException("Event not found");
        }
        UUID ownerTenantUserUuid = data.getTenantUserUuid();
        if (ownerTenantUserUuid == null || !ownerTenantUserUuid.equals(requesterOrganizerUuid)) {
            log.warn("Event ownership check failed eventId={} requesterOrganizerUuid={} ownerTenantUserUuid={}",
                    eventId, requesterOrganizerUuid, ownerTenantUserUuid);
            throw new AccessDeniedException("You do not own this event");
        }
    }
}
