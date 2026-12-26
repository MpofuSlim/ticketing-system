package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.config.MarketTimeZone;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryBookingDTO;
import com.innbucks.bookingservice.dto.GuestListRequestDTO;
import com.innbucks.bookingservice.dto.TicketTypeBookingsDTO;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.export.CsvExports;
import com.innbucks.bookingservice.security.AuthenticatedCaller;
import com.innbucks.bookingservice.service.BookingService;
import com.innbucks.bookingservice.service.GuestListService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * An event's guest list, one row per ticket, for its organizer and InnBucks
 * staff: a page at a time with search, as a CSV file, counted per ticket type,
 * or whole. {@link GuestListService} says who may read it.
 */
@RestController
@RequestMapping("/bookings")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Bookings", description = "Create, query, confirm, and cancel bookings.")
public class GuestListController {

    private static final String READERS =
            "hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_OFFICER','PRODUCT_MANAGER')";

    /** One answer for a role that may not and for an event that is someone else's. */
    private static final String NOT_ALLOWED = """
            { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
            """;
    private static final String NO_SESSION = """
            { "code": "401 UNAUTHORIZED", "message": "Invalid token", "data": null }
            """;
    /** One ticket, as every list here shows it. */
    private static final String TICKET = """
            {
              "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
              "bookingItemId": "6d7e8f9a-0b1c-4d2e-9f3a-4b5c6d7e8f9a",
              "userEmail": "alice@example.com",
              "customerName": "Alice Moyo",
              "phoneNumber": "+263771234567",
              "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "status": "CONFIRMED",
              "confirmationNumber": "INN-20260502-AB12CD",
              "seatId": "22222222-3333-4444-5555-666666666666",
              "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
              "categoryName": "VIP",
              "rowLabel": "GA",
              "seatNumber": 2,
              "ticketNumber": "20260502-*****-**C6R",
              "priceAtBooking": 100.00,
              "currency": "USD",
              "paymentMethod": "ECOCASH",
              "paymentMethodLabel": "EcoCash",
              "attendeeName": "Tendai Ncube",
              "attendeeEmail": "tendai@example.com",
              "attendeePhone": "+263772000000",
              "termsVersion": null,
              "termsAcceptedAt": null,
              "answers": [],
              "addOns": [],
              "holderName": "Tendai Ncube",
              "bookedAt": "2026-05-02T17:45:00+02:00",
              "updatedAt": "2026-05-02T17:46:00+02:00",
              "expiresAt": null
            }
            """;

    private final GuestListService guestList;
    private final BookingService bookingService;
    private final CsvExports csvExports;
    private final MarketTimeZone marketTimeZone;

    // ---- a page of it ----------------------------------------------------------------------

    @PostMapping("/by-event/{eventId}/guest-list")
    @PreAuthorize(READERS)
    @Operation(summary = "An event's guest list, a page at a time, with search",
            description = "One row per ticket, newest booking first: the same rows as `GET /bookings/by-event/{eventId}`. "
                    + "What to show goes in the body, and every field of it is optional; no body at all is the "
                    + "first 50 tickets.\n\n"
                    + "- `page` from 0, `size` 1 to 200 (default 50).\n"
                    + "- `status`: CONFIRMED is paid, PENDING is held and not paid yet, CANCELLED is lapsed, "
                    + "cancelled or refunded.\n"
                    + "- `categoryId`: only that ticket type.\n"
                    + "- `search`, at most 100 characters: part of the buyer's or the guest's name or email, or of "
                    + "the confirmation number; at least 4 digits of either's phone number, typed any way "
                    + "(`077 123 4567`); a whole assigned number (`T014`); or a whole ticket number, any case, "
                    + "dashes optional. Part of a ticket number finds nothing: the number opens the gate, and the "
                    + "list shows it masked.\n\n"
                    + "It is a POST because what is searched for is a person's details, which a URL would leave in "
                    + "logs and browser histories. It changes nothing.\n\n"
                    + "Organizers read their own events; SUPER_ADMIN, PRODUCT_MANAGER and PRODUCT_OFFICER any event.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = false,
            content = @Content(mediaType = "application/json",
                    schema = @Schema(implementation = GuestListRequestDTO.class),
                    examples = {
                            @ExampleObject(name = "Search the paid tickets", value = """
                                    { "page": 0, "size": 50, "status": "CONFIRMED", "search": "ncube" }
                                    """),
                            @ExampleObject(name = "The first page of everything", value = "{}")}))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The page, with how many tickets match in all",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "One match", value = """
                                    { "code": "200 OK", "message": "Guest list", "data": { "content": [
                                    """ + TICKET + """
                                    ], "totalElements": 1, "totalPages": 1, "number": 0, "size": 50, "first": true, "last": true, "empty": false } }
                                    """),
                            @ExampleObject(name = "Nothing matches", value = """
                                    { "code": "200 OK", "message": "Guest list", "data": { "content": [],
                                      "totalElements": 0, "totalPages": 0, "number": 0, "size": 50, "first": true, "last": true, "empty": true } }
                                    """)})),
            @ApiResponse(responseCode = "400", description = "A field is out of range or not readable",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Page too large", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "size": "must be between 1 and 200" } }
                                    """),
                            @ExampleObject(name = "Search too long", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "search": "must be at most 100 characters" } }
                                    """)})),
            @ApiResponse(responseCode = "401", description = "Missing or invalid session",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = NO_SESSION))),
            @ApiResponse(responseCode = "403", description = "Not an organizer or staff, or another organizer's event",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = NOT_ALLOWED)))
    })
    public ResponseEntity<ApiResult<Page<CategoryBookingDTO>>> page(
            @PathVariable UUID eventId, @Valid @RequestBody(required = false) GuestListRequestDTO wanted,
            Authentication authentication) {
        // What was searched for is a person: never in a log line.
        log.debug("POST /bookings/by-event/{}/guest-list", eventId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Guest list", guestList.page(eventId, wanted,
                        AuthenticatedCaller.organizerUuid(authentication),
                        AuthenticatedCaller.isPlatformStaff(authentication))));
    }

    // ---- as a file ---------------------------------------------------------------------------

    @GetMapping(value = "/by-event/{eventId}/guest-list/export", produces = "text/csv")
    @PreAuthorize(READERS)
    @Operation(summary = "An event's guest list as CSV",
            description = "The guest list as a file, one row per ticket, oldest booking first, for the door or a "
                    + "spreadsheet. `status=CONFIRMED` is everyone who has paid; `categoryId` is one ticket type; "
                    + "left out, every ticket ever booked. Times are the market's.\n\n"
                    + "After the columns below come the event's booking questions, one column each, named as the "
                    + "question was asked. Ticket numbers are masked, as on every list: the number opens the gate.\n\n"
                    + "The file is always whole: more than 100,000 tickets are refused (`EXPORT_TOO_LARGE`), never "
                    + "cut. An account runs one export at a time and a few run at once: past that it is 429 "
                    + "`EXPORT_BUSY`, try again after `retryAfterSeconds`.\n\n"
                    + "Organizers read their own events; SUPER_ADMIN, PRODUCT_MANAGER and PRODUCT_OFFICER any event.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The file (no envelope)",
                    content = @Content(mediaType = "text/csv", examples = @ExampleObject(value = """
                            confirmationNumber,status,bookedAt,customerName,phoneNumber,userEmail,holderName,attendeePhone,attendeeEmail,ticketType,priceTier,fare,seat,gate,assignedNumber,ticketNumber,price,currency,promoCode,discountAmount,paymentMethod,addOns,soldBy,T-shirt size
                            INN-20260502-AB12CD,CONFIRMED,2026-05-02T17:45:00+02:00,Alice Moyo,+263771234567,alice@example.com,Alice Moyo,,,VIP,Early bird,,,,T014,20260502-*****-**K2D,90.00,USD,EARLY10,10.00,EcoCash,Parking pass; Meal voucher,,L
                            INN-20260502-AB12CD,CONFIRMED,2026-05-02T17:45:00+02:00,Alice Moyo,+263771234567,alice@example.com,Tendai Ncube,+263772000000,tendai@example.com,VIP,,,,,T015,20260502-*****-**C6R,100.00,USD,,,EcoCash,,,M
                            """))),
            @ApiResponse(responseCode = "400", description = "More tickets than one file holds, or a filter that is not readable",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Too large", value = """
                                    { "code": "400 BAD_REQUEST", "message": "This export has 128,540 tickets and one file holds at most 100,000. Choose one ticket type or one status.",
                                      "data": { "errorCode": "EXPORT_TOO_LARGE", "tickets": 128540, "maxTickets": 100000 } }
                                    """),
                            @ExampleObject(name = "Unknown ticket type id", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "categoryId": "Must be a valid UUID." } }
                                    """)})),
            @ApiResponse(responseCode = "401", description = "Missing or invalid session",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = NO_SESSION))),
            @ApiResponse(responseCode = "403", description = "Not an organizer or staff, or another organizer's event",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = NOT_ALLOWED))),
            @ApiResponse(responseCode = "429", description = "An export of this account is running, or every place is taken",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "429 TOO_MANY_REQUESTS", "message": "An export is already running. Please wait for it to finish, then try again.",
                              "data": { "errorCode": "EXPORT_BUSY", "retryAfterSeconds": 30 } }
                            """)))
    })
    public void export(@PathVariable UUID eventId,
                       @Parameter(description = "Only tickets of bookings in this state.")
                       @RequestParam(required = false) Booking.BookingStatus status,
                       @Parameter(description = "Only this ticket type.")
                       @RequestParam(required = false) UUID categoryId,
                       Authentication authentication, HttpServletResponse response) {
        guestList.requireOwner(eventId, AuthenticatedCaller.organizerUuid(authentication),
                AuthenticatedCaller.isPlatformStaff(authentication));
        log.info("Guest list export eventId={} status={} categoryId={}", eventId, status, categoryId);
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        csvExports.send(CsvExports.Export.GUEST_LIST, authentication,
                "guest-list_" + eventId + "_" + LocalDate.now(marketTimeZone.zone()) + ".csv",
                out -> guestList.writeCsv(eventId, categoryId, status, out), response);
    }

    // ---- counted -------------------------------------------------------------------------------

    @GetMapping("/by-event/{eventId}/ticket-types")
    @PreAuthorize(READERS)
    @Operation(summary = "An event's tickets per ticket type: how many, for how much, and the newest of them",
            description = "One entry per ticket type that has ever been booked. seat-service builds the event's "
                    + "analytics from it. `pendingPlaces` and `paidPlaces` leave out an infant on a lap, who has a "
                    + "ticket and no seat. `revenue` is per currency, never added across them. `items` is one page "
                    + "of each ticket type's tickets, newest booking first: `page` from 0, `size` 1 to 100 "
                    + "(default 20).\n\n"
                    + "Organizers read their own events; SUPER_ADMIN, PRODUCT_MANAGER and PRODUCT_OFFICER any event.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The ticket types; empty when nothing was ever booked",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "200 OK", "message": "Ticket types", "data": [ {
                                "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                "tickets": 120, "pendingTickets": 4, "paidTickets": 100, "cancelledTickets": 16,
                                "pendingPlaces": 4, "paidPlaces": 98,
                                "lastBookedAt": "2026-05-02T17:45:00+02:00",
                                "revenue": [
                                  { "currency": "USD", "pendingTickets": 4, "paidTickets": 96, "pending": 400.00, "paid": 9400.00 },
                                  { "currency": "ZWG", "pendingTickets": 0, "paidTickets": 4, "pending": 0, "paid": 10720.00 }
                                ],
                                "items": [
                            """ + TICKET + """
                            ] } ] }
                            """))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid session",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = NO_SESSION))),
            @ApiResponse(responseCode = "403", description = "Not an organizer or staff, or another organizer's event",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = NOT_ALLOWED)))
    })
    public ResponseEntity<ApiResult<List<TicketTypeBookingsDTO>>> ticketTypes(
            @PathVariable UUID eventId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Ticket types", guestList.ticketTypes(eventId, page, size,
                        AuthenticatedCaller.organizerUuid(authentication),
                        AuthenticatedCaller.isPlatformStaff(authentication))));
    }

    // ---- whole ---------------------------------------------------------------------------------

    @GetMapping("/by-category/{categoryId}")
    @PreAuthorize(READERS)
    @Operation(
            summary = "List bookings by seat category",
            description = "Returns one row per booked seat in the given category, oldest booking first, " +
                    "including who bought it and when. Includes CANCELLED bookings — filter client-side if you need " +
                    "to exclude them. Restricted to EVENT_ORGANIZER because it exposes customer emails. The guest " +
                    "list's page and export take the category too, and are what a screen or a file should use.\n\n" +
                    "**Who is coming (V22):** every row carries the purchaser's `customerName`, and — when the purchaser " +
                    "named a guest for that ticket — `attendeeName`/`attendeeEmail`/`attendeePhone`. `holderName` is " +
                    "the attendee if named, else the purchaser: print that for a guest list. `paymentMethod` / " +
                    "`paymentMethodLabel` (V29): how the booking was paid, absent when not recorded.\n\n" +
                    "**Ticket numbers are the gate credential**, so `ticketNumber` here is always masked " +
                    "(`20260502-*****-**K2D`). `bookingItemId` addresses a ticket for the attendee edit."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Bookings returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CategoryBookingDTO.class),
                            examples = @ExampleObject(name = "Bookings by category", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Bookings retrieved successfully",
                                      "data": [
                                        {
                                          "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                          "bookingItemId": "f1c0d2e3-2345-6789-abcd-ef0123456789",
                                          "userEmail": "alice@example.com",
                                          "customerName": "Alice Moyo",
                                          "phoneNumber": "+263771234567",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "status": "CONFIRMED",
                                          "confirmationNumber": "INN-20260502-AB12CD",
                                          "seatId": "11111111-2222-3333-4444-555555555555",
                                          "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "categoryName": "VIP",
                                          "rowLabel": "GA",
                                          "seatNumber": 1,
                                          "ticketNumber": "20260502-*****-**K2D",
                                          "priceAtBooking": 100.00,
                                          "paymentMethod": "ECOCASH",
                                          "paymentMethodLabel": "EcoCash",
                                          "attendeeName": null,
                                          "attendeeEmail": null,
                                          "attendeePhone": null,
                                          "holderName": "Alice Moyo",
                                          "bookedAt": "2026-05-02T15:45:00Z",
                                          "updatedAt": "2026-05-02T15:46:00Z",
                                          "expiresAt": null
                                        },
                                        {
                                          "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                          "bookingItemId": "0a9b8c7d-6e5f-4a3b-9c2d-1e0f9a8b7c6d",
                                          "userEmail": "alice@example.com",
                                          "customerName": "Alice Moyo",
                                          "phoneNumber": "+263771234567",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "status": "CONFIRMED",
                                          "confirmationNumber": "INN-20260502-AB12CD",
                                          "seatId": "22222222-3333-4444-5555-666666666666",
                                          "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "categoryName": "VIP",
                                          "rowLabel": "GA",
                                          "seatNumber": 2,
                                          "ticketNumber": "20260502-*****-**C6R",
                                          "priceAtBooking": 100.00,
                                          "paymentMethod": "ECOCASH",
                                          "paymentMethodLabel": "EcoCash",
                                          "attendeeName": "Tendai Ncube",
                                          "attendeeEmail": "tendai@example.com",
                                          "attendeePhone": "+263772000000",
                                          "holderName": "Tendai Ncube",
                                          "bookedAt": "2026-05-02T15:45:00Z",
                                          "updatedAt": "2026-05-02T15:46:00Z",
                                          "expiresAt": null
                                        }
                                      ]
                                    }
                                    """)
                    )
            ),
            @ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Authenticated but not EVENT_ORGANIZER")
    })
    public ResponseEntity<ApiResult<Collection<CategoryBookingDTO>>> ofTicketType(
            @PathVariable UUID categoryId, Authentication authentication) {
        return ResponseEntity.ok(ApiResult.ok("Bookings retrieved successfully", guestList.ofTicketType(categoryId,
                AuthenticatedCaller.organizerUuid(authentication), AuthenticatedCaller.isPlatformStaff(authentication))));
    }

    @GetMapping("/by-event/{eventId}")
    @PreAuthorize(READERS)
    @Operation(
            summary = "List bookings by event",
            description = "Returns one row per booked seat across every category in the given event, oldest " +
                    "booking first. Includes CANCELLED bookings — caller filters. " +
                    "Restricted to EVENT_ORGANIZER because it exposes customer emails.\n\n" +
                    "**A screen shows a page of it instead** (`POST /bookings/by-event/{eventId}/guest-list`, " +
                    "which also searches), and a file comes from the export " +
                    "(`GET /bookings/by-event/{eventId}/guest-list/export`): this list holds every ticket ever " +
                    "booked, a big event's is tens of megabytes, and it is written while it is read, so one that " +
                    "fails half way is an answer that cannot be parsed. Show that as an error.\n\n" +
                    "**This is the organizer's guest list (V22):** one row per ticket, each with the purchaser's " +
                    "`customerName` and, when named, the ticket's `attendeeName`/`attendeeEmail`/`attendeePhone`. " +
                    "`holderName` = attendee if named, else purchaser. Filter `status == CONFIRMED` for who has actually paid. " +
                    "`paymentMethod` (V29) is how the booking was paid: INNBUCKS, ECOCASH or CARD (a ZimSwitch-enabled " +
                    "bank card), with `paymentMethodLabel` in words; both are absent when not recorded (unpaid, or " +
                    "confirmed before V29 and not backfilled).\n\n" +
                    "**A ticket a promo code reduced** carries `promoCode`, `discountAmount` and " +
                    "`priceBeforeDiscount` (what it cost before the code); `priceAtBooking` is what was paid. " +
                    "All three are absent on a ticket the code did not reduce, including one in a category " +
                    "the code does not cover.\n\n" +
                    "**Ticket numbers are the gate credential**, so `ticketNumber` here is always masked " +
                    "(`20260502-*****-**K2D`) and there is no QR. To find one " +
                    "ticket a customer reads out, send `?ticketNumber=` (any case, dashes optional): the answer is " +
                    "that ticket's row alone, or an empty list. `bookingItemId` addresses a ticket for the attendee " +
                    "edit (`PUT /bookings/{bookingId}/items/{bookingItemId}/attendee`)."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Bookings returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CategoryBookingDTO.class),
                            examples = @ExampleObject(name = "Bookings by event", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Bookings retrieved successfully",
                                      "data": [
                                        {
                                          "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                          "bookingItemId": "5c6d7e8f-9a0b-4c1d-8e2f-3a4b5c6d7e8f",
                                          "userEmail": "alice@example.com",
                                          "customerName": "Alice Moyo",
                                          "phoneNumber": "+263771234567",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "status": "CONFIRMED",
                                          "confirmationNumber": "INN-20260502-AB12CD",
                                          "seatId": "11111111-2222-3333-4444-555555555555",
                                          "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "categoryName": "VIP",
                                          "rowLabel": "GA",
                                          "seatNumber": 1,
                                          "ticketNumber": "20260502-*****-**K2D",
                                          "priceAtBooking": 100.00,
                                          "paymentMethod": "ECOCASH",
                                          "paymentMethodLabel": "EcoCash",
                                          "attendeeName": null,
                                          "attendeeEmail": null,
                                          "attendeePhone": null,
                                          "holderName": "Alice Moyo",
                                          "bookedAt": "2026-05-02T15:45:00Z",
                                          "updatedAt": "2026-05-02T15:46:00Z",
                                          "expiresAt": null
                                        },
                                        {
                                          "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                          "bookingItemId": "6d7e8f9a-0b1c-4d2e-9f3a-4b5c6d7e8f9a",
                                          "userEmail": "alice@example.com",
                                          "customerName": "Alice Moyo",
                                          "phoneNumber": "+263771234567",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "status": "CONFIRMED",
                                          "confirmationNumber": "INN-20260502-AB12CD",
                                          "seatId": "22222222-3333-4444-5555-666666666666",
                                          "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "categoryName": "VIP",
                                          "rowLabel": "GA",
                                          "seatNumber": 2,
                                          "ticketNumber": "20260502-*****-**C6R",
                                          "priceAtBooking": 100.00,
                                          "paymentMethod": "ECOCASH",
                                          "paymentMethodLabel": "EcoCash",
                                          "attendeeName": "Tendai Ncube",
                                          "attendeeEmail": "tendai@example.com",
                                          "attendeePhone": "+263772000000",
                                          "holderName": "Tendai Ncube",
                                          "bookedAt": "2026-05-02T15:45:00Z",
                                          "updatedAt": "2026-05-02T15:46:00Z",
                                          "expiresAt": null
                                        },
                                        {
                                          "bookingId": "c5d1e3f4-3456-7890-abcd-ef0123456789",
                                          "bookingItemId": "7e8f9a0b-1c2d-4e3f-8a4b-5c6d7e8f9a0b",
                                          "userEmail": "carol@example.com",
                                          "customerName": "Carol Dube",
                                          "phoneNumber": "+263773000000",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "status": "PENDING",
                                          "confirmationNumber": "INN-20260502-1F56CA",
                                          "seatId": "33333333-4444-5555-6666-777777777777",
                                          "categoryId": "9e2c5b4f-2d1f-4a28-8b1c-2e5c8a7b6d22",
                                          "categoryName": "GA",
                                          "rowLabel": "GA",
                                          "seatNumber": 1,
                                          "ticketNumber": "20260502-*****-**B3G",
                                          "priceAtBooking": 54.00,
                                          "discountAmount": 6.00,
                                          "promoCode": "EARLY10",
                                          "priceBeforeDiscount": 60.00,
                                          "attendeeName": null,
                                          "attendeeEmail": null,
                                          "attendeePhone": null,
                                          "holderName": "Carol Dube",
                                          "bookedAt": "2026-05-02T14:00:00Z",
                                          "updatedAt": null,
                                          "expiresAt": "2026-05-02T14:05:00Z"
                                        }
                                      ]
                                    }
                                    """)
                    )
            ),
            @ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Authenticated but not EVENT_ORGANIZER")
    })
    public ResponseEntity<ApiResult<Collection<CategoryBookingDTO>>> ofEvent(
            @PathVariable UUID eventId,
            @Parameter(description = "One ticket number a customer reads out "
                    + "(any case, dashes optional). Returns that ticket's row only, or an empty list.",
                    example = "20260502-3fq7m-x9k2d")
            @RequestParam(required = false) String ticketNumber,
            @Parameter(description = "An assigned number (V34), e.g. a bib "
                    + "(any case). Returns the rows of the tickets that carry it — one per category that has "
                    + "it — or an empty list.", example = "T014")
            @RequestParam(required = false) String assignedNumber,
            Authentication authentication) {
        UUID organizerUuid = AuthenticatedCaller.organizerUuid(authentication);
        boolean staff = AuthenticatedCaller.isPlatformStaff(authentication);
        Collection<CategoryBookingDTO> tickets;
        if (ticketNumber != null) {
            tickets = bookingService.findInEventByTicketNumber(eventId, ticketNumber, organizerUuid, staff);
        } else if (assignedNumber != null) {
            tickets = bookingService.findInEventByAssignedNumber(eventId, assignedNumber, organizerUuid, staff);
        } else {
            tickets = guestList.ofEvent(eventId, organizerUuid, staff);
        }
        return ResponseEntity.ok(ApiResult.ok("Bookings retrieved successfully", tickets));
    }
}
