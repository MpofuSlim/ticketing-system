package com.innbucks.bookingservice.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CancelledEventDTO;
import com.innbucks.bookingservice.exception.BadRequestException;
import com.innbucks.bookingservice.refund.BookingRefund;
import com.innbucks.bookingservice.refund.EventCancellationService;
import com.innbucks.bookingservice.refund.PostponementRefundService;
import com.innbucks.bookingservice.refund.RefundOwedDTO;
import com.innbucks.bookingservice.refund.RefundsOwedService;
import com.innbucks.bookingservice.security.AuthenticatedCaller;
import com.innbucks.bookingservice.security.JwtAuthDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A cancelled or postponed event's bookings (TIC-58): event-service's
 * hand-over, the buyer's postponement refund, and the refunds-owed list.
 */
@RestController
@RequestMapping("/bookings")
@Tag(name = "Bookings: cancelled and postponed events",
        description = "Refunds owed when an organizer cancels an event, and the refund a buyer may ask for after "
                + "a postponement.")
@Slf4j
public class EventRefundController {

    /** Kept well under event-service's read timeout; the job finishes the rest within a minute. */
    static final Duration HAND_OVER_BUDGET = Duration.ofSeconds(5);

    private final EventCancellationService cancellations;
    private final PostponementRefundService postponementRefunds;
    private final RefundsOwedService refundsOwed;
    private final com.innbucks.bookingservice.config.MarketTimeZone marketTimeZone;
    private final String expectedInternalToken;
    private final String deploymentCountry;

    public EventRefundController(EventCancellationService cancellations,
                                 PostponementRefundService postponementRefunds,
                                 RefundsOwedService refundsOwed,
                                 com.innbucks.bookingservice.config.MarketTimeZone marketTimeZone,
                                 @Value("${innbucks.internal-api-token:}") String expectedInternalToken,
                                 @Value("${innbucks.country:ZW}") String deploymentCountry) {
        this.cancellations = cancellations;
        this.postponementRefunds = postponementRefunds;
        this.refundsOwed = refundsOwed;
        this.marketTimeZone = marketTimeZone;
        this.expectedInternalToken = expectedInternalToken;
        this.deploymentCountry = deploymentCountry;
    }

    // ---------------------------------------------------------- hand-over

    @PostMapping("/internal/events/{eventId}/cancellation")
    @SecurityRequirements()
    @Operation(summary = "An event was cancelled (internal)",
            description = "event-service hands a cancellation over (X-Internal-Token; edge-denied). The event's "
                    + "bookings are cancelled for up to 5 seconds here; whatever is left, a job finishes within "
                    + "a minute. Safe to call again.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value = """
                    {"code":"200 OK","message":"Cancellation received",
                     "data":{"bookingsCancelled":212,"refundsOwed":180,"complete":true}}
                    """))),
            @ApiResponse(responseCode = "401", content = @Content(examples = @ExampleObject(value = """
                    {"code":"401 UNAUTHORIZED","message":"Missing or invalid X-Internal-Token","data":null}
                    """)))
    })
    public ResponseEntity<ApiResult<EventCancellationService.Progress>> handOver(
            @PathVariable UUID eventId,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody CancelledEventDTO body) {
        if (!authorizedInternal(internalToken)) {
            log.warn("Unauthorized POST /bookings/internal/events/{}/cancellation", eventId);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Missing or invalid X-Internal-Token"));
        }
        if (body == null || body.getCancelledAt() == null) {
            throw new BadRequestException("cancelledAt is required");
        }
        body.setEventId(eventId);
        log.info("POST /bookings/internal/events/{}/cancellation", eventId);
        return ResponseEntity.ok(ApiResult.ok("Cancellation received",
                cancellations.handOver(body, HAND_OVER_BUDGET)));
    }

    // ------------------------------------------------- postponement refund

    /** The answer to a postponement refund. */
    @Schema(name = "PostponementRefund")
    public record PostponementRefundDTO(
            @Schema(example = "INN-20261130-4F2A9C") String confirmationNumber,
            @Schema(example = "CANCELLED", description = "The booking's status: always CANCELLED.") String status,
            @Schema(example = "25.00", description = "The money coming back; absent for a free booking.")
            @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal amount,
            @Schema(example = "USD") @JsonInclude(JsonInclude.Include.NON_NULL) String currency,
            @Schema(example = "150.0000", description = "Loyalty points coming back; absent when none.")
            @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal pointsUsed,
            @Schema(example = "INNBUCKS", description = "INNBUCKS sends the money back; ORGANIZER: the buyer paid "
                    + "cash at the box office and collects it there. Absent for a free booking.")
            @JsonInclude(JsonInclude.Include.NON_NULL) BookingRefund.RefundedBy refundedBy) {

        static PostponementRefundDTO of(PostponementRefundService.Result result) {
            BookingRefund r = result.refund();
            return new PostponementRefundDTO(result.confirmationNumber(), result.status(),
                    r == null ? null : r.getAmount(), r == null ? null : r.getCurrency(),
                    r == null ? null : r.getPointsUsed(), r == null ? null : r.getRefundedBy());
        }
    }

    private static final String REFUND_DESCRIPTION = """
            After an organizer postpones an event, a buyer who bought before the postponement may ask for their
            money back until `refundWindowUntil` (on the event). The booking is cancelled, its tickets stop
            working, and the seats go back on sale. The money comes back from whoever holds it: InnBucks for
            every online payment, the organizer for box office cash (`refundedBy`). Asking twice answers the
            first refund.

            Refused (409, `data.errorCode`): NOT_POSTPONED, NO_REFUND_OFFERED (the organizer chose 0 days),
            REFUND_WINDOW_CLOSED (`data.refundWindowUntil`), BOUGHT_AFTER_POSTPONEMENT, TICKET_SCANNED,
            NOT_REFUNDABLE (not a paid booking), EVENT_CANCELLED (the refund is already on its way).
            503 TRY_AGAIN when the event could not be checked.
            """;

    @PostMapping("/{bookingId}/postponement-refund")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Ask for a refund after a postponement (signed in)", description = REFUND_DESCRIPTION
            + "\nThe booking must be the caller's (its email or phone). Anyone else gets 404, like an unknown booking.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value = """
                    {"code":"200 OK","message":"Refund on its way","data":{"confirmationNumber":"INN-20261130-4F2A9C",
                     "status":"CANCELLED","amount":25.00,"currency":"USD","refundedBy":"INNBUCKS"}}
                    """))),
            @ApiResponse(responseCode = "404", content = @Content(examples = @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"Booking not found","data":null}
                    """))),
            @ApiResponse(responseCode = "409", content = @Content(examples = {
                    @ExampleObject(name = "Window closed", value = """
                            {"code":"409 CONFLICT","message":"The time to ask for a refund has passed.",
                             "data":{"errorCode":"REFUND_WINDOW_CLOSED","refundWindowUntil":"2026-12-14T09:15:00+02:00"}}
                            """),
                    @ExampleObject(name = "No refund offered", value = """
                            {"code":"409 CONFLICT","message":"The organiser isn't offering refunds for this postponement.",
                             "data":{"errorCode":"NO_REFUND_OFFERED"}}
                            """),
                    @ExampleObject(name = "Ticket used", value = """
                            {"code":"409 CONFLICT","message":"A ticket on this booking has already been used, so it can't be refunded.",
                             "data":{"errorCode":"TICKET_SCANNED"}}
                            """)})),
            @ApiResponse(responseCode = "503", content = @Content(examples = @ExampleObject(value = """
                    {"code":"503 SERVICE_UNAVAILABLE","message":"We couldn't check the event just now. Please try again.",
                     "data":{"errorCode":"TRY_AGAIN"}}
                    """)))
    })
    public ResponseEntity<ApiResult<PostponementRefundDTO>> refund(
            @Parameter(description = "Booking UUID") @PathVariable UUID bookingId,
            Authentication authentication) {
        boolean isAdmin = authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
        // TIC-174: the number counts as the caller's only when a phone proved it.
        String phone = authentication.getDetails() instanceof JwtAuthDetails d ? d.provenPhone() : null;
        String canonicalPhone = phone == null || phone.isBlank() ? null
                : com.innbucks.bookingservice.util.MsisdnValidator.normalizeToE164(phone, deploymentCountry)
                        .orElse(null);
        PostponementRefundService.Result result = postponementRefunds.refundForCaller(bookingId,
                authentication.getName(), canonicalPhone, isAdmin);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Refund on its way", PostponementRefundDTO.of(result)));
    }

    @PostMapping("/view/{viewToken}/postponement-refund")
    @SecurityRequirements()
    @Operation(summary = "Ask for a refund after a postponement (booking link)", description = REFUND_DESCRIPTION
            + "\nNo session: the booking's link token (`viewToken`, given only to the buyer) is the credential. "
            + "An unknown token is 404.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value = """
                    {"code":"200 OK","message":"Refund on its way","data":{"confirmationNumber":"INN-20261130-4F2A9C",
                     "status":"CANCELLED","amount":25.00,"currency":"USD","refundedBy":"INNBUCKS"}}
                    """))),
            @ApiResponse(responseCode = "404", content = @Content(examples = @ExampleObject(value = """
                    {"code":"404 NOT_FOUND","message":"Booking not found","data":null}
                    """))),
            @ApiResponse(responseCode = "409", content = @Content(examples = @ExampleObject(value = """
                    {"code":"409 CONFLICT","message":"The time to ask for a refund has passed.",
                     "data":{"errorCode":"REFUND_WINDOW_CLOSED","refundWindowUntil":"2026-12-14T09:15:00+02:00"}}
                    """)))
    })
    public ResponseEntity<ApiResult<PostponementRefundDTO>> refundByLink(
            @Parameter(description = "The booking's link token") @PathVariable String viewToken) {
        PostponementRefundService.Result result = postponementRefunds.refundByViewToken(viewToken);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Refund on its way", PostponementRefundDTO.of(result)));
    }

    // -------------------------------------------------------- refunds owed

    private static final String LIST_DESCRIPTION = """
            Who is owed what because an event was cancelled or postponed, newest first. Platform staff
            (SUPER_ADMIN, PRODUCT_MANAGER, PRODUCT_OFFICER) see every organizer's; an organizer sees their own
            events' (the box office cash they hand back, refundedBy ORGANIZER, and what InnBucks pays back, which
            comes off their settlement). Filters, all optional: eventId, reason, refundedBy, from/to (market-local
            dates, inclusive). Status is OWED for every row until refunds are paid out (a later step).
            """;

    @GetMapping("/refunds")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER','PRODUCT_OFFICER')")
    @Operation(summary = "Refunds owed", description = LIST_DESCRIPTION)
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value = """
                    {"code":"200 OK","message":"Refunds owed","data":{"content":[{
                      "refundId":"5b7c1e2a-9d3f-4a6b-8c7d-1e2f3a4b5c6d","eventId":"0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b",
                      "eventTitle":"Jazz Night","confirmationNumber":"INN-20261130-4F2A9C","buyerName":"Tendai Moyo",
                      "buyerPhone":"+263771234567","buyerEmail":"tendai@example.com","amount":25.00,"currency":"USD",
                      "paymentRail":"ECOCASH","paymentMethodLabel":"EcoCash","reason":"EVENT_CANCELLED",
                      "refundedBy":"INNBUCKS","status":"OWED","createdAt":"2026-11-30T09:16:02+02:00"}],
                      "totalElements":1,"totalPages":1,"number":0,"size":50}}
                    """))),
            @ApiResponse(responseCode = "400", content = @Content(examples = @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"Your session is missing organizer identity. Please sign out and log in again.","data":null}
                    """))),
            @ApiResponse(responseCode = "403", content = @Content(examples = @ExampleObject(value = """
                    {"code":"403 FORBIDDEN","message":"Access denied","data":null}
                    """)))
    })
    public ResponseEntity<ApiResult<Page<RefundOwedDTO>>> list(
            @RequestParam(required = false) UUID eventId,
            @RequestParam(required = false) BookingRefund.Reason reason,
            @RequestParam(required = false) BookingRefund.RefundedBy refundedBy,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            Authentication authentication) {
        UUID organizer = scope(authentication);
        Page<RefundOwedDTO> rows = refundsOwed.list(organizer, eventId, reason, refundedBy,
                startOf(from), endOf(to), page, size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok("Refunds owed", rows));
    }

    @GetMapping(value = "/refunds/export", produces = "text/csv")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_MANAGER','PRODUCT_OFFICER')")
    @Operation(summary = "Refunds owed (CSV)", description = LIST_DESCRIPTION
            + "\nThe same rows as a CSV file, at most 20,000; times in UTC (createdAtUtc).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(mediaType = "text/csv", examples = @ExampleObject(value = """
                    refundId,eventId,eventTitle,confirmationNumber,buyerName,buyerPhone,buyerEmail,amount,currency,pointsUsed,paymentMethod,reason,refundedBy,status,createdAtUtc
                    5b7c1e2a-9d3f-4a6b-8c7d-1e2f3a4b5c6d,0b9a8f3e-7c1d-4e2f-9a3b-5c6d7e8f9a0b,Jazz Night,INN-20261130-4F2A9C,Tendai Moyo,+263771234567,tendai@example.com,25.00,USD,,EcoCash,EVENT_CANCELLED,INNBUCKS,OWED,2026-11-30T07:16:02
                    """)))
    })
    public ResponseEntity<String> export(
            @RequestParam(required = false) UUID eventId,
            @RequestParam(required = false) BookingRefund.Reason reason,
            @RequestParam(required = false) BookingRefund.RefundedBy refundedBy,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            Authentication authentication) {
        UUID organizer = scope(authentication);
        String csv = refundsOwed.csv(organizer, eventId, reason, refundedBy, startOf(from), endOf(to));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv"))
                .cacheControl(CacheControl.noStore())
                .header("Content-Disposition", "attachment; filename=\"refunds-owed.csv\"")
                .body(csv);
    }

    /** Staff see everyone's (null); an organizer only their own. */
    private static UUID scope(Authentication authentication) {
        if (AuthenticatedCaller.isPlatformStaff(authentication)) {
            return null;
        }
        UUID organizer = AuthenticatedCaller.organizerUuid(authentication);
        if (organizer == null) {
            throw new BadRequestException(
                    "Your session is missing organizer identity. Please sign out and log in again.");
        }
        return organizer;
    }

    /** The start of a market-local day, in UTC. */
    private LocalDateTime startOf(LocalDate day) {
        return day == null ? null : utcOf(day);
    }

    /** The end of a market-local day (exclusive), in UTC. */
    private LocalDateTime endOf(LocalDate day) {
        return day == null ? null : utcOf(day.plusDays(1));
    }

    private LocalDateTime utcOf(LocalDate day) {
        return day.atStartOfDay(marketTimeZone.zone()).withZoneSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime();
    }

    private boolean authorizedInternal(String presented) {
        if (expectedInternalToken == null || expectedInternalToken.isBlank() || presented == null) {
            return false;
        }
        return MessageDigest.isEqual(expectedInternalToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}
