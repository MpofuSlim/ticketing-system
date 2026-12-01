package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.NotFoundException;
import com.innbucks.bookingservice.refund.PostponementRefundService;
import com.innbucks.bookingservice.service.TicketRenderingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The postponement refund on the buyer's own ticket page (TIC-128). The
 * postponement message tells a buyer to open "the ticket link we sent you, and
 * choose Refund"; that link is {@code /bookings/view/{token}/tickets}, which
 * this service draws, so the refund lives here too: the ticket page links to
 * {@code GET /bookings/view/{token}/refund} (what they get back, and a
 * confirm button), whose form POSTs to the same path.
 *
 * <p>HTML in, HTML out, no JavaScript: it works in any browser a WhatsApp or
 * SMS link opens. The link token is the credential, exactly as for
 * {@code POST /bookings/view/{viewToken}/postponement-refund} (the JSON twin,
 * for clients that draw their own screen), and the refund itself is
 * {@link PostponementRefundService#refundByViewToken}: same checks, same
 * refusals, same words. A GET never changes anything, so a link preview or a
 * prefetch can't take a refund.
 */
@RestController
@Tag(name = "Public ticket artifacts")
public class TicketRefundPageController {

    private static final String TOKEN = "{token:[0-9a-f]{32}}";
    static final String CHANGED_MESSAGE = "Your booking changed just now. Please open your ticket link and try again.";

    private final PostponementRefundService refunds;
    private final TicketRenderingService pages;

    @Value("${innbucks.tickets.public-base-url:}")
    private String publicBaseUrl;

    public TicketRefundPageController(PostponementRefundService refunds, TicketRenderingService pages) {
        this.refunds = refunds;
        this.pages = pages;
    }

    @GetMapping(value = "/bookings/view/" + TOKEN + "/refund", produces = MediaType.TEXT_HTML_VALUE)
    @SecurityRequirements({})
    @Operation(summary = "The buyer's postponement refund page (HTML)",
            description = "Public, by the booking's link token. While the buyer can take the refund their "
                    + "organizer offered after a postponement: what they get back, that the tickets stop working, "
                    + "and a button whose form POSTs to this same path. Otherwise a page saying why not, in the "
                    + "words `POST /bookings/view/{viewToken}/postponement-refund` would answer. A booking already "
                    + "refunded shows the result. Changes nothing. 404 for an unknown token.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "HTML page: confirm, or already refunded",
                    content = @Content(mediaType = MediaType.TEXT_HTML_VALUE)),
            @ApiResponse(responseCode = "409", description = "HTML page: why the refund can't be taken",
                    content = @Content(mediaType = MediaType.TEXT_HTML_VALUE)),
            @ApiResponse(responseCode = "503", description = "HTML page: the event couldn't be checked, try again",
                    content = @Content(mediaType = MediaType.TEXT_HTML_VALUE)),
            @ApiResponse(responseCode = "404", description = "Unknown token", content = @Content)
    })
    public ResponseEntity<String> refundPage(@PathVariable String token) {
        Booking booking = refunds.snapshotByViewToken(token);
        if (booking == null) {
            return notFound();
        }
        if (PostponementRefundService.refundTaken(booking)) {
            return html(HttpStatus.OK, pages.refundDonePageHtml(booking.getConfirmationNumber(),
                    refunds.refundOf(booking)));
        }
        try {
            return html(HttpStatus.OK, pages.refundConfirmPageHtml(booking, refunds.offer(booking), publicBaseUrl));
        } catch (ApiProblemException refused) {
            return html(refused.getStatus(), pages.refundRefusedPageHtml(refused.getMessage(), booking, publicBaseUrl));
        }
    }

    @PostMapping(value = "/bookings/view/" + TOKEN + "/refund", produces = MediaType.TEXT_HTML_VALUE)
    @SecurityRequirements({})
    @Operation(summary = "Take the postponement refund from the buyer's page (HTML form)",
            description = "Public, by the booking's link token; the form on `GET /bookings/view/{token}/refund` "
                    + "posts here (any body is ignored). The same refund as "
                    + "`POST /bookings/view/{viewToken}/postponement-refund`: the booking is cancelled, its tickets "
                    + "stop working and the refund is recorded as owed. Posting again shows the first refund. "
                    + "A refusal is a page in the refusal's own words, with its status.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "HTML page: refunded",
                    content = @Content(mediaType = MediaType.TEXT_HTML_VALUE)),
            @ApiResponse(responseCode = "409", description = "HTML page: why the refund can't be taken",
                    content = @Content(mediaType = MediaType.TEXT_HTML_VALUE)),
            @ApiResponse(responseCode = "503", description = "HTML page: the event couldn't be checked, try again",
                    content = @Content(mediaType = MediaType.TEXT_HTML_VALUE)),
            @ApiResponse(responseCode = "404", description = "Unknown token", content = @Content)
    })
    public ResponseEntity<String> takeRefund(@PathVariable String token) {
        try {
            PostponementRefundService.Result result = refunds.refundByViewToken(token);
            return html(HttpStatus.OK, pages.refundDonePageHtml(result.confirmationNumber(), result.refund()));
        } catch (NotFoundException unknown) {
            return notFound();
        } catch (ApiProblemException refused) {
            return html(refused.getStatus(), pages.refundRefusedPageHtml(refused.getMessage(),
                    refunds.snapshotByViewToken(token), publicBaseUrl));
        } catch (ObjectOptimisticLockingFailureException changed) {
            return html(HttpStatus.CONFLICT, pages.refundRefusedPageHtml(CHANGED_MESSAGE,
                    refunds.snapshotByViewToken(token), publicBaseUrl));
        }
    }

    private static ResponseEntity<String> html(HttpStatusCode status, String body) {
        return ResponseEntity.status(status)
                .contentType(MediaType.TEXT_HTML)
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    private static ResponseEntity<String> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
    }
}
