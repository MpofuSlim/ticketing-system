package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.exception.BadRequestException;
import com.innbucks.bookingservice.util.MsisdnMasking;
import com.innbucks.bookingservice.dto.BookingResponseDTO;
import com.innbucks.bookingservice.dto.ExtendHoldRequestDTO;
import com.innbucks.bookingservice.dto.CategoryBookingDTO;
import com.innbucks.bookingservice.dto.CategoryTierCountDTO;
import com.innbucks.bookingservice.dto.ConfirmBookingRequestDTO;
import com.innbucks.bookingservice.dto.CreateBookingRequestDTO;
import com.innbucks.bookingservice.dto.CustomerTicketDTO;
import com.innbucks.bookingservice.dto.PublicBookingResponseDTO;
import com.innbucks.bookingservice.dto.TicketWindow;
import com.innbucks.bookingservice.dto.EventActiveCountDTO;
import com.innbucks.bookingservice.dto.CategoryActiveCountDTO;
import com.innbucks.bookingservice.security.AuthenticatedCaller;
import com.innbucks.bookingservice.security.JwtAuthDetails;
import com.innbucks.bookingservice.service.BookingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/bookings")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Bookings", description = "Create, query, confirm, and cancel bookings.")
public class BookingController {

    private final BookingService bookingService;
    private final com.innbucks.bookingservice.client.UserServiceClient userServiceClient;
    private final com.innbucks.bookingservice.service.EventChangeNotificationService eventChangeNotificationService;

    /**
     * Shared secret payment-service must present on PATCH
     * /bookings/{id}/confirm. Booking confirm is service-to-service only —
     * it's called from payment-service after a successful payment to flip
     * PENDING -> CONFIRMED + trigger loyalty earn/redeem. Previously
     * permitAll, so anyone with a UUID could confirm someone else's
     * booking, burning their loyalty points before any payment landed.
     */
    @Value("${innbucks.internal-api-token}")
    private String expectedInternalToken;

    /**
     * Cell country (ISO 3166-1 alpha-2), used as the default region when
     * validating a customer-supplied phone number that lacks a {@code +}
     * country code. Same pin the rest of the service uses.
     */
    @Value("${innbucks.country:ZW}")
    private String deploymentCountry;

    // Swagger bodies several endpoints share — text blocks are compile-time
    // constants, so an annotation can reference them. Each is exactly what the
    // running service renders for the case, and package-private so
    // BookingErrorExamplesPostgresIT can compare real responses against them:
    // an example nothing executes drifts silently.
    static final String EXAMPLE_BAD_ID = """
            { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "id": "Must be a valid UUID." } }
            """;
    static final String EXAMPLE_CONCURRENT_UPDATE = """
            { "code": "409 CONFLICT", "message": "This booking was changed by another request at the same time. Please refresh it and try again.", "data": { "errorCode": "CONCURRENT_UPDATE" } }
            """;
    static final String EXAMPLE_NOT_PENDING = """
            { "code": "409 CONFLICT", "message": "Only pending bookings can be confirmed — this one isn't in that state.", "data": null }
            """;
    static final String EXAMPLE_DEPENDENCY_DOWN = """
            { "code": "503 SERVICE_UNAVAILABLE", "message": "We're having trouble reaching part of the system right now. Please try again in a moment.", "data": null }
            """;
    static final String EXAMPLE_NOT_FOUND = """
            { "code": "404 NOT_FOUND", "message": "Booking not found", "data": null }
            """;
    static final String EXAMPLE_INVALID_JWT = """
            { "code": "401 UNAUTHORIZED", "message": "Invalid token", "data": null }
            """;
    static final String EXAMPLE_FORBIDDEN = """
            { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
            """;
    static final String EXAMPLE_BAD_INTERNAL_TOKEN = """
            { "code": "401 UNAUTHORIZED", "message": "Missing or invalid X-Internal-Token", "data": null }
            """;
    static final String EXAMPLE_NOT_AN_OBJECT = """
            { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "body": "The request body must be a single JSON object." } }
            """;
    static final String EXAMPLE_UNREADABLE_HOLD_UNTIL = """
            { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "holdUntil": "Must be an ISO-8601 date-time." } }
            """;
    static final String EXAMPLE_HOLD_NOT_EXTENDABLE = """
            { "code": "409 CONFLICT", "message": "This booking's seat hold can no longer be extended — it's not in a PENDING state.", "data": null }
            """;
    // The default 5-minute hold; the number is app.booking.hold-ttl-minutes.
    static final String EXAMPLE_HOLD_CAP_REACHED = """
            { "code": "409 CONFLICT", "message": "Your seat reservation has expired. Please start a new booking and complete payment within 5 minutes.", "data": null }
            """;
    // retryAfterSeconds counts down to the booking's payment window; 742 is an example.
    static final String EXAMPLE_PAYMENT_IN_PROGRESS = """
            { "code": "409 CONFLICT", "message": "A payment for this booking is still open. If you don't complete it, the booking is released automatically.", "data": { "errorCode": "PAYMENT_IN_PROGRESS", "retryAfterSeconds": 742 } }
            """;
    static final String EXAMPLE_SEAT_SERVICE_DOWN = """
            { "code": "503 SERVICE_UNAVAILABLE", "message": "We're having trouble checking seat availability right now. Please try again in a moment.", "data": null }
            """;
    // POST /bookings when the event is not on sale (event-service V15).
    static final String EXAMPLE_SALES_NOT_STARTED = """
            { "code": "409 CONFLICT", "message": "Tickets for this event go on sale on 14 Nov 2026 at 10:00.", "data": { "errorCode": "SALES_NOT_STARTED", "salesStartDateTime": "2026-11-14T10:00:00+02:00" } }
            """;
    static final String EXAMPLE_EVENT_ENDED = """
            { "code": "409 CONFLICT", "message": "This event has ended, so tickets are no longer on sale.", "data": { "errorCode": "EVENT_ENDED" } }
            """;
    // POST /bookings after the event's sales end (event-service V22): the time at the market offset.
    static final String EXAMPLE_SALES_PAUSED = """
            { "code": "409 CONFLICT", "message": "Ticket sales for this event are paused. Please check back soon.", "data": { "errorCode": "SALES_PAUSED" } }
            """;
    // POST /bookings past an event's per-buyer limit (TIC-53).
    static final String EXAMPLE_TICKET_LIMIT_REACHED = """
            { "code": "409 CONFLICT", "message": "You can book only 2 more tickets for this event with this phone number (the limit is 4 tickets).", "data": { "errorCode": "TICKET_LIMIT_REACHED", "limit": 4, "remaining": 2 } }
            """;
    static final String EXAMPLE_OPEN_BOOKING_EXISTS = """
            { "code": "409 CONFLICT", "message": "This phone number already has an unpaid booking for this event. Pay for it, or book again after 14:30.", "data": { "errorCode": "OPEN_BOOKING_EXISTS", "holdExpiresAt": "2026-12-10T14:30:00+02:00" } }
            """;
    static final String EXAMPLE_SALES_CLOSED = """
            { "code": "409 CONFLICT", "message": "Ticket sales for this event have closed.", "data": { "errorCode": "SALES_CLOSED", "salesEndDateTime": "2026-12-05T18:00:00+02:00" } }
            """;
    // The same refusal on the S2S extend-hold, where times are UTC.
    static final String EXAMPLE_HOLD_SALES_CLOSED = """
            { "code": "409 CONFLICT", "message": "Ticket sales for this event have closed.", "data": { "errorCode": "SALES_CLOSED", "salesEndDateTime": "2026-12-05T16:00:00Z" } }
            """;
    static final String EXAMPLE_EVENT_NOT_FOUND = """
            { "code": "404 NOT_FOUND", "message": "Event not found", "data": { "errorCode": "EVENT_NOT_FOUND" } }
            """;
    // POST /bookings when the terms or answers are refused (V32).
    static final String EXAMPLE_TERMS_NOT_ACCEPTED = """
            { "code": "400 BAD_REQUEST", "message": "Please accept the event's terms and conditions.", "data": { "errorCode": "TERMS_NOT_ACCEPTED", "termsVersion": 2 } }
            """;
    static final String EXAMPLE_TERMS_CHANGED = """
            { "code": "409 CONFLICT", "message": "The event's terms and conditions have changed. Please read them and accept again.", "data": { "errorCode": "TERMS_CHANGED", "termsVersion": 3 } }
            """;
    static final String EXAMPLE_ANSWERS_INVALID = """
            { "code": "400 BAD_REQUEST", "message": "Please check your answers.", "data": { "errorCode": "ANSWERS_INVALID", "answers": { "seats[0].7b1e2c4a-0d3f-4e5a-9b6c-1a2b3c4d5e03": "Must be a date like 1990-05-21.", "seats[1].7b1e2c4a-0d3f-4e5a-9b6c-1a2b3c4d5e02": "This question is required." } } }
            """;
    // POST /bookings when an add-on is refused (V33).
    static final String EXAMPLE_ADD_ONS_INVALID = """
            { "code": "400 BAD_REQUEST", "message": "Please check the add-ons you chose.", "data": { "errorCode": "ADD_ONS_INVALID", "addOns": { "seats[1].a1b2c3d4-0e1f-4a2b-8c3d-4e5f6a7b8c01": "This add-on isn't sold with this ticket." } } }
            """;
    static final String EXAMPLE_FARES_INVALID = """
            { "code": "400 BAD_REQUEST", "message": "Please check the fares you chose.", "data": { "errorCode": "FARES_INVALID", "fares": { "seats[1].fareType": "This ticket type doesn't offer this fare." } } }
            """;
    static final String EXAMPLE_INFANT_NEEDS_ADULT = """
            { "code": "400 BAD_REQUEST", "message": "Each infant on a lap needs another ticket in the same booking: 2 infants, 1 other ticket.", "data": { "errorCode": "INFANT_NEEDS_ADULT", "infants": 2, "otherTickets": 1 } }
            """;
    static final String EXAMPLE_ADD_ON_SOLD_OUT = """
            { "code": "409 CONFLICT", "message": "Only 1 \\"Parking pass\\" left. Please choose fewer.", "data": { "errorCode": "ADD_ON_SOLD_OUT", "addOnId": "a1b2c3d4-0e1f-4a2b-8c3d-4e5f6a7b8c01", "remaining": 1 } }
            """;
    // POST /bookings in ZWG (TIC-180).
    public static final String EXAMPLE_CURRENCY_NOT_OFFERED = """
            { "code": "409 CONFLICT", "message": "This event sells in USD only.", "data": { "errorCode": "CURRENCY_NOT_OFFERED" } }
            """;
    public static final String EXAMPLE_TICKET_TYPE_NOT_IN_ZWG = """
            { "code": "409 CONFLICT", "message": "\\"General\\" isn't sold in ZiG. Pay in USD or choose another ticket type.", "data": { "errorCode": "CURRENCY_NOT_OFFERED", "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11" } }
            """;
    public static final String EXAMPLE_NO_ZWG_RATE = """
            { "code": "409 CONFLICT", "message": "ZiG isn't available for this event right now. Please pay in USD.", "data": { "errorCode": "CURRENCY_NOT_OFFERED" } }
            """;
    public static final String EXAMPLE_ZWG_RATE_UNCHECKED = """
            { "code": "503 SERVICE_UNAVAILABLE", "message": "We couldn't check the ZiG rate just now. Please try again.", "data": { "errorCode": "TRY_AGAIN" } }
            """;
    static final String EXAMPLE_EVENT_UNCHECKED = """
            { "code": "503 SERVICE_UNAVAILABLE", "message": "We couldn't check this event just now. Please try again.", "data": { "errorCode": "TRY_AGAIN" } }
            """;

    /** {@code POST /bookings} with no admission pass (every event without a queue); not a mapping. */
    public ResponseEntity<ApiResult<BookingResponseDTO>> createBooking(CreateBookingRequestDTO request,
                                                                     Authentication authentication) {
        return createBooking(request, authentication, null);
    }

    @PostMapping
    @Operation(summary = "Create booking", description = "Creates a new pending booking. The phone number is taken from the JWT when present, otherwise from the request body's `phoneNumber`. " +
            "Open to every customer — registration tier does not gate booking. A flat per-booking seat ceiling (`app.booking.max-seats-per-booking`, default 20) applies equally to everyone.\n\n" +
            "**Purchaser name (V22):** `customerName` is required for guest bookings; an authenticated customer may omit it and the " +
            "name on their profile (JWT firstName/lastName) is used. A value in the body always wins.\n\n" +
            "**Attendees (V22):** each `seats[i]` may carry an optional `attendee` — who will hold THAT ticket. Tickets are issued " +
            "in request order, so `items[i]` is `seats[i]`. On confirmation, each ticket's WhatsApp QR goes to its HOLDER: an " +
            "attendee with their own `phoneNumber` receives their ticket directly and the purchaser does NOT get a copy (if that " +
            "send fails, the QR falls back to the purchaser to forward). Tickets without an attendee phone go to the purchaser; an " +
            "attendee `email` additionally gets a one-ticket confirmation. The purchaser's email remains the full-booking receipt. " +
            "An attendee phone is validated exactly like the purchaser's (400 on a malformed number, stored E.164).\n\n" +
            "**Currency (TIC-180):** optional `currency`, USD (the default) or ZWG, any case. ZWG only on an event that sells in ZWG " +
            "(see GET /bookings/currencies/{eventId}): every amount on the booking (totalAmount, discountAmount, addOnsAmount, each " +
            "item's priceAtBooking and add-on price) is then in ZWG, fixed now, and the booking's `currency` says so. Refusals: " +
            "409 CURRENCY_NOT_OFFERED (the event sells in USD only, a ticket type has no ZWG price, or there is no official rate " +
            "right now) and 503 TRY_AGAIN (the rate could not be checked).")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201",
                    description = "Booking created",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BookingResponseDTO.class),
                            examples = @ExampleObject(name = "Booking created (request: {\"eventId\":\"3fa85f64-...\",\"customerName\":\"Alice Moyo\",\"phoneNumber\":\"+263771234567\",\"userEmail\":\"alice@example.com\",\"seats\":[{\"categoryId\":\"8f1d4a3e-...\"},{\"categoryId\":\"8f1d4a3e-...\",\"attendee\":{\"fullName\":\"Tendai Ncube\",\"phoneNumber\":\"+263772000000\",\"email\":\"tendai@example.com\"}}]})", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Booking created successfully",
                                      "data": {
                                        "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "userEmail": "alice@example.com",
                                        "customerName": "Alice Moyo",
                                        "phoneNumber": "+263771234567",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "confirmationNumber": "INN-20260502-AB12CD",
                                        "status": "PENDING",
                                        "totalAmount": 200.00,
                                        "currency": "USD",
                                        "tenantUserUuid": "7e9a1c2b-4d5f-46a7-89b0-1c2d3e4f5a6b",
                                        "pointsUsed": null,
                                        "cashAmount": null,
                                        "items": [
                                          {
                                            "seatId": "11111111-2222-3333-4444-555555555555",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "GA",
                                            "seatNumber": 1,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": "20260502-3FQ7M-X9K2D",
                                            "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)",
                                            "attendeeName": null
                                          },
                                          {
                                            "seatId": "22222222-3333-4444-5555-666666666666",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "GA",
                                            "seatNumber": 2,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": "20260502-8TN4W-2HC6R",
                                            "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)",
                                            "attendeeName": "Tendai Ncube",
                                            "attendeeEmail": "tendai@example.com",
                                            "attendeePhone": "+263772000000"
                                          }
                                        ],
                                        "createdAt": "2026-05-02T15:45:00Z",
                                        "updatedAt": null,
                                        "expiresAt": "2026-05-02T15:50:00Z"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Validation or domain error (includes exceeding the per-booking seat ceiling, a missing purchaser name, or a malformed purchaser/attendee phone). TERMS_NOT_ACCEPTED: the event has terms and acceptedTermsVersion is missing (data.termsVersion is the current one). ANSWERS_INVALID: data.answers maps seats[i].<questionId> to what is wrong with that ticket's answer. ADD_ONS_INVALID: data.addOns maps seats[i].<addOnId> to what is wrong with that choice. Nothing was held.",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Terms not accepted (TERMS_NOT_ACCEPTED)", value = EXAMPLE_TERMS_NOT_ACCEPTED),
                            @ExampleObject(name = "Answers missing or wrong (ANSWERS_INVALID)", value = EXAMPLE_ANSWERS_INVALID),
                            @ExampleObject(name = "An add-on not sold with that ticket, or chosen twice (ADD_ONS_INVALID)", value = EXAMPLE_ADD_ONS_INVALID),
                            @ExampleObject(name = "A fare the ticket type doesn't offer, or an unknown one (FARES_INVALID)", value = EXAMPLE_FARES_INVALID),
                            @ExampleObject(name = "More infants on a lap than other tickets (INFANT_NEEDS_ADULT)", value = EXAMPLE_INFANT_NEEDS_ADULT),
                            @ExampleObject(name = "Missing purchaser name (guest)", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Please provide your full name.", "data": null }
                                    """),
                            @ExampleObject(name = "Malformed attendee phone", value = """
                                    { "code": "400 BAD_REQUEST", "message": "The phone number for attendee \\"Tendai Ncube\\" doesn't look valid. Please enter it in full international format, e.g. +263772000000.", "data": null }
                                    """),
                            @ExampleObject(name = "Bean validation (per-field)", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "seats[1].attendee.fullName": "Attendee full name is required", "seats[1].attendee.email": "Attendee email is not a valid email address" } }
                                    """),
                            @ExampleObject(name = "Unreadable field (an id that is not a UUID), keyed by its JSON path", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "seats[0].categoryId": "Must be a valid UUID." } }
                                    """),
                            @ExampleObject(name = "currency neither USD nor ZWG", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "currency": "Must be USD or ZWG." } }
                                    """),
                            @ExampleObject(name = "Body is not JSON", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "body": "The request body is not valid JSON." } }
                                    """),
                            @ExampleObject(name = "Body is JSON but not one object (e.g. an array)", value = EXAMPLE_NOT_AN_OBJECT),
                            @ExampleObject(name = "Promo code unknown or switched off", value = """
                                    { "code": "400 BAD_REQUEST", "message": "This promo code is not valid for this event.", "data": { "errorCode": "PROMO_CODE_INVALID" } }
                                    """),
                            @ExampleObject(name = "Promo code expired", value = """
                                    { "code": "400 BAD_REQUEST", "message": "This promo code has expired.", "data": { "errorCode": "PROMO_CODE_EXPIRED" } }
                                    """),
                            @ExampleObject(name = "Promo code not for these tickets", value = """
                                    { "code": "400 BAD_REQUEST", "message": "This promo code doesn't apply to the tickets you chose.", "data": { "errorCode": "PROMO_CODE_NOT_APPLICABLE" } }
                                    """),
                            @ExampleObject(name = "Promo code would make a ticket free", value = """
                                    { "code": "400 BAD_REQUEST", "message": "This promo code takes off more than a ticket costs.", "data": { "errorCode": "PROMO_CODE_TOO_LARGE" } }
                                    """),
                            @ExampleObject(name = "Seating plan: this ticket type isn't on the plan (NOT_ON_SEATING_PLAN)", value = """
                                    { "code": "400 BAD_REQUEST", "message": "\"Balcony\" isn't sold on this event's seating plan. Please choose another ticket type.", "data": { "errorCode": "NOT_ON_SEATING_PLAN", "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11" } }
                                    """),
                            @ExampleObject(name = "Seating plan: the section doesn't sell this ticket type (SECTION_NOT_ON_SALE)", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Section F doesn't sell \"General\" tickets. Please choose another section, or leave it out.", "data": { "errorCode": "SECTION_NOT_ON_SALE", "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11", "sectionCode": "F" } }
                                    """),
                            @ExampleObject(name = "Seating plan: a seat this ticket type doesn't sell, or named twice (SEAT_NOT_ON_SALE)", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Seat N1:A:5 isn't sold as \"General\". Please choose another seat, or leave it out for the best available.", "data": { "errorCode": "SEAT_NOT_ON_SALE", "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11", "seatKey": "N1:A:5" } }
                                    """),
                            @ExampleObject(name = "A section on an event with no seating plan (SECTION_NOT_ON_SALE)", value = """
                                    { "code": "400 BAD_REQUEST", "message": "This event isn't sold by section. Leave the section out.", "data": { "errorCode": "SECTION_NOT_ON_SALE" } }
                                    """)
                    })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "Nothing was held. Not enough tickets left in a category the request names; the "
                            + "promo code is used up (overall, or by this buyer); or the event is not on sale right "
                            + "now: SALES_NOT_STARTED (data.salesStartDateTime, at the market offset, is when sales "
                            + "open; the message says it in words), SALES_CLOSED (data.salesEndDateTime is when "
                            + "sales closed), SALES_PAUSED (the organizer or InnBucks paused sales for now) or EVENT_ENDED; or the event's terms changed after checkout opened: "
                            + "TERMS_CHANGED (data.termsVersion is the new version; show the terms again); or an add-on "
                            + "has reached its limit: ADD_ON_SOLD_OUT (data.addOnId, data.remaining). On an event sold "
                            + "on a seating plan (TIC-40): not enough places left for a ticket type "
                            + "(TICKET_TYPE_SOLD_OUT) or in the section asked for (SECTION_SOLD_OUT), both with "
                            + "data.categoryId (and data.sectionCode); the plan is still a draft "
                            + "(SEATING_PLAN_NOT_PUBLISHED); or the plan changed while the booking was made "
                            + "(SEATING_PLAN_CHANGED: send the same request again); or a seat the request names "
                            + "was taken first (SEAT_TAKEN: data.seatKey, data.seatKeys every one taken, "
                            + "data.nearby up to five free seats of the same type nearby, nearest first). On an "
                            + "event with a per-buyer limit (maxTicketsPerPhone, TIC-53), counted by phoneNumber: "
                            + "the phone already has an unpaid booking for the event (OPEN_BOOKING_EXISTS: "
                            + "data.holdExpiresAt is when that hold ends; pay it, or book after then), or these "
                            + "tickets would take the phone past the limit (TICKET_LIMIT_REACHED: data.limit, "
                            + "data.remaining).",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Sales have not opened yet (SALES_NOT_STARTED)",
                                    value = EXAMPLE_SALES_NOT_STARTED),
                            @ExampleObject(name = "Ticket sales have closed (SALES_CLOSED)", value = EXAMPLE_SALES_CLOSED),
                            @ExampleObject(name = "Ticket sales are paused (SALES_PAUSED)", value = EXAMPLE_SALES_PAUSED),
                            @ExampleObject(name = "The event has ended (EVENT_ENDED)", value = EXAMPLE_EVENT_ENDED),
                            @ExampleObject(name = "Past the per-buyer limit (TICKET_LIMIT_REACHED)",
                                    value = EXAMPLE_TICKET_LIMIT_REACHED),
                            @ExampleObject(name = "This phone already has an unpaid booking (OPEN_BOOKING_EXISTS)",
                                    value = EXAMPLE_OPEN_BOOKING_EXISTS),
                            @ExampleObject(name = "The terms changed after checkout opened (TERMS_CHANGED)",
                                    value = EXAMPLE_TERMS_CHANGED),
                            @ExampleObject(name = "An add-on has reached its limit (ADD_ON_SOLD_OUT)",
                                    value = EXAMPLE_ADD_ON_SOLD_OUT),
                            @ExampleObject(name = "Sold out", value = """
                            { "code": "409 CONFLICT", "message": "Not enough tickets left in \\"VIP\\". Please choose fewer tickets or a different category.", "data": null }
                            """),
                            @ExampleObject(name = "Seating plan: not enough places of a ticket type (TICKET_TYPE_SOLD_OUT)", value = """
                            { "code": "409 CONFLICT", "message": "Not enough \"General\" tickets left. Please choose fewer tickets or a different ticket type.", "data": { "errorCode": "TICKET_TYPE_SOLD_OUT", "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11" } }
                            """),
                            @ExampleObject(name = "Seating plan: not enough places in the section (SECTION_SOLD_OUT)", value = """
                            { "code": "409 CONFLICT", "message": "Not enough \"General\" tickets left in section N1. Please choose fewer tickets or another section.", "data": { "errorCode": "SECTION_SOLD_OUT", "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11", "sectionCode": "N1" } }
                            """),
                            @ExampleObject(name = "Seating plan: a named seat was taken first (SEAT_TAKEN)", value = """
                            { "code": "409 CONFLICT", "message": "Seat N1:A:7 was just taken. Please choose another seat.", "data": { "errorCode": "SEAT_TAKEN", "seatKey": "N1:A:7", "seatKeys": ["N1:A:7"], "nearby": ["N1:A:6", "N1:A:8", "N1:A:9", "N1:A:4", "N1:A:10"] } }
                            """),
                            @ExampleObject(name = "Seating plan still a draft (SEATING_PLAN_NOT_PUBLISHED)", value = """
                            { "code": "409 CONFLICT", "message": "Tickets for this event go on sale once its seating plan is published. Please check back soon.", "data": { "errorCode": "SEATING_PLAN_NOT_PUBLISHED" } }
                            """),
                            @ExampleObject(name = "Seating plan changed meanwhile (SEATING_PLAN_CHANGED)", value = """
                            { "code": "409 CONFLICT", "message": "The seating plan for this event changed just now. Please try again.", "data": { "errorCode": "SEATING_PLAN_CHANGED" } }
                            """),
                            @ExampleObject(name = "Promo code used up", value = """
                            { "code": "409 CONFLICT", "message": "This promo code has been used up.", "data": { "errorCode": "PROMO_CODE_USED_UP" } }
                            """),
                            @ExampleObject(name = "ZWG: the event sells in USD only, or ZWG is switched off (CURRENCY_NOT_OFFERED)",
                                    value = EXAMPLE_CURRENCY_NOT_OFFERED),
                            @ExampleObject(name = "ZWG: a ticket type with no ZWG price (CURRENCY_NOT_OFFERED)",
                                    value = EXAMPLE_TICKET_TYPE_NOT_IN_ZWG),
                            @ExampleObject(name = "ZWG: no official rate right now (CURRENCY_NOT_OFFERED)",
                                    value = EXAMPLE_NO_ZWG_RATE),
                            @ExampleObject(name = "Promo code limit reached for this buyer", value = """
                            { "code": "409 CONFLICT", "message": "You've already used this promo code as many times as it allows.", "data": { "errorCode": "PROMO_CODE_LIMIT_REACHED" } }
                            """)
                    })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "EVENT_NOT_FOUND: the event is a draft, was rejected by an admin, was deleted, or "
                            + "does not exist. One answer for all four, so a draft's existence never leaks.",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(
                            name = "Event not published or unknown (EVENT_NOT_FOUND)",
                            value = EXAMPLE_EVENT_NOT_FOUND))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "Nothing was held. TOO_MANY_UNPAID_BOOKINGS: the purchaser's phone already has 5 "
                            + "unpaid bookings made in the last 15 minutes (paid ones never count); "
                            + "data.retryAfterSeconds is when the oldest leaves that window. Pay for an existing "
                            + "booking instead of making another. The gateway also limits POST /bookings per source "
                            + "IP (1 a second, burst 10); its 429 has an empty body.",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(
                            name = "Too many unpaid bookings for this phone (TOO_MANY_UNPAID_BOOKINGS)", value = """
                            { "code": "429 TOO_MANY_REQUESTS", "message": "This phone number has too many unpaid bookings. Pay for one of them, or try again later.", "data": { "errorCode": "TOO_MANY_UNPAID_BOOKINGS", "retryAfterSeconds": 540 } }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503",
                    description = "Nothing was held; the same request can be sent again. TRY_AGAIN: the hold's database "
                            + "transaction lost a deadlock (or serialization) race twice in a row, or a ticket or "
                            + "confirmation number it generated was already taken on every one of its retries; or "
                            + "event-service could not say whether the event is on sale (a booking is never made "
                            + "unchecked). Without errorCode: seat-service could not be asked for the category.",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Could not check whether the event is on sale (TRY_AGAIN)",
                                    value = EXAMPLE_EVENT_UNCHECKED),
                            @ExampleObject(name = "ZWG: could not check the official rate (TRY_AGAIN)",
                                    value = EXAMPLE_ZWG_RATE_UNCHECKED),
                            @ExampleObject(name = "Hold lost a lock race twice, or its references kept clashing (TRY_AGAIN)", value = """
                                    { "code": "503 SERVICE_UNAVAILABLE", "message": "We couldn't reserve your tickets just now. Please try again.", "data": { "errorCode": "TRY_AGAIN" } }
                                    """),
                            @ExampleObject(name = "seat-service unavailable", value = """
                                    { "code": "503 SERVICE_UNAVAILABLE", "message": "We're having trouble checking seat availability right now. Please try again in a moment.", "data": null }
                                    """)
                    }))
    })
    public ResponseEntity<ApiResult<BookingResponseDTO>> createBooking(
            @Valid @RequestBody CreateBookingRequestDTO request,
            Authentication authentication,
            @io.swagger.v3.oas.annotations.Parameter(description = "Required on an event with an on-sale queue "
                    + "(the event's `queue` is set, TIC-52): the admissionPass the queue gave this phone. Ignored "
                    + "on any other event.")
            @org.springframework.web.bind.annotation.RequestHeader(value = "X-Admission-Pass", required = false)
            String admissionPass
    ) {
        boolean authenticated = authentication != null
                && authentication.isAuthenticated()
                && !"anonymousUser".equals(authentication.getPrincipal());

        String phoneNumber = authenticated ? extractPhoneNumber(authentication) : null;
        if (phoneNumber == null || phoneNumber.isBlank()) {
            phoneNumber = request.getPhoneNumber();
        }
        if (phoneNumber == null || phoneNumber.isBlank()) {
            throw new BadRequestException("Please provide your phone number.");
        }
        // Validate + canonicalise to E.164 before it's stored and later sent to
        // WhatsApp. A malformed number (wrong length for its country, stray
        // characters) otherwise sails through to Twilio and fails delivery with
        // error 63024 ("invalid recipient") long after the booking is created —
        // a silent no-ticket. Reject it here with an actionable 400 instead, and
        // store the normalised +E.164 form so downstream always has a clean value.
        String normalizedPhone = com.innbucks.bookingservice.util.MsisdnValidator
                .normalizeToE164(phoneNumber, deploymentCountry)
                .orElseThrow(() -> new BadRequestException(
                        "That phone number doesn't look valid. Please enter it in full "
                                + "international format, e.g. +263772000000."));
        phoneNumber = normalizedPhone;

        // Resolve the registered customer's email from user-service — but ONLY
        // for AUTHENTICATED callers, and only as a FALLBACK when neither the JWT
        // nor the request body carried one. An anonymous (phone-only) booking is
        // a guest by definition: the phone is client-supplied and, for a true
        // guest, will not resolve to a registered customer, so the lookup is a
        // doomed round trip. Worse, on the booking hot path it's one user-service
        // call PER guest booking — enough, under load, to saturate user-service
        // and trip this client's circuit breaker. Skipping it keeps user-service
        // off the guest path entirely (mirrors the event-service tenant-lookup
        // skip in #168).
        //
        // This lookup used to ALSO carry the customer's registration tier, which
        // fed a per-tier seat-count ladder. Tier no longer gates anything — every
        // customer books on the same terms — so only the email is read now. A
        // failed/absent lookup is not an error: the booking simply has no email,
        // exactly as a guest booking does. Guests were never blocked here either
        // way; the registered-only requirement is on RETRIEVAL (the GET
        // endpoints), not creation.
        String userEmail = authenticated ? authentication.getName() : request.getUserEmail();
        if ((userEmail == null || userEmail.isBlank()) && authenticated) {
            try {
                com.innbucks.bookingservice.dto.ApiResult<com.innbucks.bookingservice.dto.CustomerTierResponseDTO> result =
                        userServiceClient.getCustomerTier(phoneNumber);
                com.innbucks.bookingservice.dto.CustomerTierResponseDTO data =
                        result == null ? null : result.getData();
                userEmail = data == null ? null : data.getEmail();
            } catch (Exception ex) {
                log.warn("user-service customer lookup failed phoneNumber={} cause={}",
                        MsisdnMasking.mask(phoneNumber), ex.toString());
                // userEmail stays null — the booking is recorded phone-only.
            }
        }
        if (userEmail != null && userEmail.isBlank()) {
            userEmail = null;
        }

        // The purchaser's full name (V22). Body value wins; an authenticated
        // customer falls back to the JWT's firstName/lastName so the existing
        // app flow keeps working without a form change; a guest must supply
        // it. Resolved here and written BACK onto the request so the service
        // reads one authoritative value — same convention as phoneNumber.
        String customerName = trimToNull(request.getCustomerName());
        if (customerName == null && authenticated) {
            customerName = jwtDisplayName(authentication);
        }
        if (customerName == null) {
            throw new BadRequestException("Please provide your full name.");
        }
        request.setCustomerName(customerName);

        // Per-ticket attendees (V22): trim, and validate + canonicalise any
        // attendee phone exactly as the purchaser's — a malformed number
        // would otherwise be stored and fail silently at Twilio when that
        // attendee's QR is sent. Written back normalised.
        for (CreateBookingRequestDTO.SeatItemRequest seat : request.getSeats()) {
            CreateBookingRequestDTO.AttendeeRequest attendee = seat.getAttendee();
            if (attendee == null) {
                continue;
            }
            String fullName = trimToNull(attendee.getFullName());
            attendee.setFullName(fullName);
            attendee.setEmail(trimToNull(attendee.getEmail()));
            String attendeePhone = trimToNull(attendee.getPhoneNumber());
            attendee.setPhoneNumber(attendeePhone); // blank -> null; replaced by E.164 below when present
            if (attendeePhone != null) {
                String normalizedAttendeePhone = com.innbucks.bookingservice.util.MsisdnValidator
                        .normalizeToE164(attendeePhone, deploymentCountry)
                        .orElseThrow(() -> new BadRequestException(
                                "The phone number for attendee \"" + fullName + "\" doesn't look valid. "
                                        + "Please enter it in full international format, e.g. +263772000000."));
                attendee.setPhoneNumber(normalizedAttendeePhone);
            }
        }

        log.info("POST /bookings userEmailDomain={} phoneNumber={} eventId={} seats={} attendees={}",
                userEmail == null ? "" : userEmail.replaceAll("(?s)^.*@", ""),
                MsisdnMasking.mask(phoneNumber), request.getEventId(), request.getSeats().size(),
                request.getSeats().stream().filter(s -> s.getAttendee() != null).count());
        BookingResponseDTO created = bookingService.createBooking(userEmail, phoneNumber, request, admissionPass);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Booking created successfully", created));
    }

    private String extractPhoneNumber(Authentication authentication) {
        Object details = authentication.getDetails();
        return details instanceof JwtAuthDetails d ? d.phoneNumber() : null;
    }

    /** The caller's own phone, only when a phone proved it (TIC-174). */
    private static String extractProvenPhone(Authentication authentication) {
        return com.innbucks.bookingservice.security.AuthenticatedCaller.provenPhone(authentication);
    }

    /**
     * "First Last" from the JWT's name claims, or null when the token carries
     * neither (system users, pre-name tokens) — in which case the body must
     * supply the purchaser's name.
     */
    private static String jwtDisplayName(Authentication authentication) {
        Object details = authentication.getDetails();
        if (!(details instanceof JwtAuthDetails d)) {
            return null;
        }
        String first = trimToNull(d.firstName());
        String last = trimToNull(d.lastName());
        if (first == null) return last;
        if (last == null) return first;
        return first + " " + last;
    }

    private static String trimToNull(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    @GetMapping("/my")
    @Operation(summary = "List my bookings", description = "Returns all bookings for the authenticated user.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Bookings returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BookingResponseDTO.class),
                            examples = @ExampleObject(name = "My bookings", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Bookings retrieved successfully",
                                      "data": [
                                        {
                                          "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                          "userEmail": "alice@example.com",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "confirmationNumber": "INN-20260502-AB12CD",
                                          "status": "CONFIRMED",
                                          "totalAmount": 200.00,
                                          "currency": "USD",
                                          "items": [
                                            {
                                              "seatId": "11111111-2222-3333-4444-555555555555",
                                              "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                              "categoryName": "VIP",
                                              "rowLabel": "A",
                                              "seatNumber": 12,
                                              "priceAtBooking": 100.00,
                                              "ticketNumber": "20260502-3FQ7M-X9K2D",
                                              "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                            },
                                            {
                                              "seatId": "22222222-3333-4444-5555-666666666666",
                                              "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                              "categoryName": "VIP",
                                              "rowLabel": "A",
                                              "seatNumber": 13,
                                              "priceAtBooking": 100.00,
                                              "ticketNumber": "20260502-8TN4W-2HC6R",
                                              "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                            }
                                          ],
                                          "createdAt": "2026-05-02T15:45:00",
                                          "updatedAt": "2026-05-02T15:50:00"
                                        }
                                      ]
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT")
    })
    public ResponseEntity<ApiResult<List<BookingResponseDTO>>> getMyBookings(Authentication authentication) {
        String userEmail = authentication.getName();
        log.debug("GET /bookings/my userEmail={}", userEmail);
        List<BookingResponseDTO> result = bookingService.getMyBookings(userEmail);
        return ResponseEntity.ok(ApiResult.ok("Bookings retrieved successfully", result));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get booking by id", description = "Returns a specific booking if it belongs to the "
            + "authenticated user. Read by platform staff (not the buyer), every `ticketNumber` is masked "
            + "(`20260502-*****-**K2D`) and `qrCode` is null: a ticket number is the gate credential.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Booking returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BookingResponseDTO.class),
                            examples = @ExampleObject(name = "Booking by id", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Booking retrieved successfully",
                                      "data": {
                                        "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "userEmail": "alice@example.com",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "confirmationNumber": "INN-20260502-AB12CD",
                                        "status": "CONFIRMED",
                                        "totalAmount": 100.00,
                                        "currency": "USD",
                                        "items": [
                                          {
                                            "seatId": "11111111-2222-3333-4444-555555555555",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "A",
                                            "seatNumber": 12,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": "20260502-3FQ7M-X9K2D",
                                            "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                          }
                                        ],
                                        "createdAt": "2026-05-02T15:45:00",
                                        "updatedAt": "2026-05-02T15:50:00"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "The id is not a UUID",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Malformed id", value = EXAMPLE_BAD_ID))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Access denied"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Booking not found")
    })
    public ResponseEntity<ApiResult<BookingResponseDTO>> getBookingById(
            @PathVariable UUID id,
            Authentication authentication
    ) {
        String userEmail = authentication.getName();
        boolean isAdmin = AuthenticatedCaller.isPlatformStaff(authentication);
        log.debug("GET /bookings/{} userEmail={} isAdmin={}", id, userEmail, isAdmin);
        return ResponseEntity.ok(ApiResult.ok("Booking retrieved successfully",
                bookingService.getBookingById(id, userEmail, isAdmin)));
    }

    /**
     * Public lookup by id — same response shape as {@link #getBookingById}
     * above, but no JWT required. The UUID is the bearer credential, mirroring
     * the existing public {@code GET /bookings/confirmation/{number}} and the
     * hosted ticket-QR endpoint: anyone who knows the id can view the booking.
     * Use case: a customer (or guest) following a magic link from the
     * confirmation email/WhatsApp who isn't logged in.
     *
     * <p>The authenticated {@code GET /bookings/{id}} above stays unchanged
     * (still ownership-scoped). Distinct path so the access model is explicit
     * in the URL.
     */
    @GetMapping("/public/{id}")
    @SecurityRequirements({})
    @Operation(summary = "Get booking by id (public, PII-free)",
            description = "Public lookup of a booking by UUID. No authentication required — access "
                    + "control is the unguessable UUID, same model as the existing public lookup by "
                    + "confirmation number. Returns a TRIMMED, PII-free view (PublicBookingResponseDTO): "
                    + "no userEmail / phoneNumber / tenantId / payment-split. Use the authenticated "
                    + "GET /bookings/{id} for the full owner view. 404 if the id is unknown.\n\n"
                    + "**Being replaced by `GET /bookings/view/{viewToken}`** (same body), keyed by the "
                    + "`viewToken` on the `POST /bookings` response instead of the booking id. The id is on staff "
                    + "screens, scan reports and logs, so anyone who reads it can open this view and its QR codes. "
                    + "This route closes behind `app.booking.id-links` (404, like an unknown id) once every client "
                    + "polls by token.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Booking returned (trimmed view)",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = PublicBookingResponseDTO.class),
                            examples = @ExampleObject(name = "Public lookup by id", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Booking retrieved successfully",
                                      "data": {
                                        "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "confirmationNumber": "INN-20260502-AB12CD",
                                        "status": "CONFIRMED",
                                        "totalAmount": 100.00,
                                        "currency": "USD",
                                        "items": [
                                          {
                                            "seatId": "11111111-2222-3333-4444-555555555555",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "A",
                                            "seatNumber": 12,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": "20260502-3FQ7M-X9K2D",
                                            "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                          }
                                        ],
                                        "createdAt": "2026-05-02T15:45:00",
                                        "expiresAt": null
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Booking not found",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "Booking not found",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "The id is not a UUID",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Malformed id", value = EXAMPLE_BAD_ID)))
    })
    public ResponseEntity<ApiResult<PublicBookingResponseDTO>> getBookingByIdPublic(@PathVariable UUID id) {
        log.debug("GET /bookings/public/{} (public lookup)", id);
        // no-store: this is the FE's post-payment polling target and its body
        // transitions PENDING -> CONFIRMED as the InnBucks code is approved. As
        // an unauthenticated GET keyed only by URL it is trivially cacheable by
        // a CDN/proxy/browser; a cached PENDING snapshot would strand the
        // customer on "awaiting confirmation" even after the booking is
        // CONFIRMED (the "only updates when I refresh" symptom). Force every
        // poll to reach the service.
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Booking retrieved successfully",
                        bookingService.getBookingByIdPublic(id)));
    }

    /**
     * The buyer's public view of their booking, by its link token (V31): the
     * checkout's status poll and the magic-link view. Replaces
     * {@code GET /bookings/public/{id}}, whose key is on staff screens and in
     * logs. The token is pinned to its shape, so no other path matches here.
     */
    @GetMapping("/view/{viewToken:[0-9a-f]{32}}")
    @SecurityRequirements({})
    @Operation(summary = "Get booking by view token (public, PII-free)",
            description = "Public. The buyer's view of their booking, keyed by `viewToken`: the value on the "
                    + "`POST /bookings` response (and on each booking of `GET /bookings/my`). Poll it after "
                    + "checkout until `status` is CONFIRMED; the tickets' `ticketNumber` and `qrCode` appear only "
                    + "then. Same body as `GET /bookings/public/{id}`, which it replaces. The buyer's page with "
                    + "every QR is `GET /bookings/view/{viewToken}/tickets`. Never cached (`no-store`). 404 if the "
                    + "token is unknown.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Booking returned (trimmed view)",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = PublicBookingResponseDTO.class),
                            examples = {
                                    @ExampleObject(name = "Awaiting payment", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Booking retrieved successfully",
                                      "data": {
                                        "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "confirmationNumber": "INN-20260502-AB12CD",
                                        "status": "PENDING",
                                        "totalAmount": 100.00,
                                        "currency": "USD",
                                        "items": [
                                          {
                                            "seatId": "11111111-2222-3333-4444-555555555555",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "A",
                                            "seatNumber": 12,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": null,
                                            "qrCode": null
                                          }
                                        ],
                                        "createdAt": "2026-05-02T15:45:00",
                                        "expiresAt": "2026-05-02T16:00:00"
                                      }
                                    }
                                    """),
                                    @ExampleObject(name = "Paid", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Booking retrieved successfully",
                                      "data": {
                                        "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "confirmationNumber": "INN-20260502-AB12CD",
                                        "status": "CONFIRMED",
                                        "totalAmount": 100.00,
                                        "currency": "USD",
                                        "items": [
                                          {
                                            "seatId": "11111111-2222-3333-4444-555555555555",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "A",
                                            "seatNumber": 12,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": "20260502-3FQ7M-X9K2D",
                                            "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                          }
                                        ],
                                        "createdAt": "2026-05-02T15:45:00",
                                        "expiresAt": null
                                      }
                                    }
                                    """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Unknown token",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "Booking not found",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<PublicBookingResponseDTO>> getBookingByViewToken(@PathVariable String viewToken) {
        // Never log the token: it opens the booking's tickets.
        log.debug("GET /bookings/view/{token} (public lookup)");
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Booking retrieved successfully",
                        bookingService.getBookingByTokenPublic(viewToken)));
    }

    /**
     * The customer's ticket wallet — "my tickets", keyed by phone number, for
     * the mobile app's UPCOMING / LIVE / PAST tabs.
     *
     * <p><b>UNAUTHENTICATED, and that is a deliberate, TEMPORARY decision made
     * with the trade-off understood.</b> Read this before extending it:
     *
     * <p>Unlike every other public endpoint here, the access-control key is NOT
     * an unguessable UUID — it is a phone number. A ZW msisdn has roughly 20
     * bits of entropy against a 122-bit UUID, so this path IS enumerable: a
     * caller can walk the numbering plan and harvest, for any number that has
     * ever bought a ticket, what events that person is attending and the
     * scannable QR that admits them. The QR is a bearer instrument — whoever
     * shows it first gets in — so the exposure here is ticket theft, not just a
     * privacy leak. {@link CustomerTicketDTO} is PII-free precisely to cap the
     * blast radius; keep it that way.
     *
     * <p><b>The planned control (an `X-Api-Key` header) does NOT close this</b>,
     * and should not be mistaken for having done so. A key shipped inside a
     * mobile app is extractable from the package, and more fundamentally it
     * authenticates the APP, not the PERSON: every install carries the same
     * value, so it cannot distinguish customer A from customer B and the
     * enumeration stays open to any caller holding a legitimate app build. What
     * actually closes it is a credential bound to THIS phone number — the
     * existing OTP pair ({@code POST /auth/otp/request} + {@code /otp/verify}
     * in user-service, already public and rate-limited) issuing a short-lived
     * number-scoped token that this endpoint requires.
     *
     * <p>Until then the only brake is the gateway's IP-keyed rate limiter on
     * {@code booking-public-phone-route}, which slows a scrape without
     * preventing one. Ship the number-scoped credential before real customers
     * and real events are behind this.
     */
    @GetMapping("/public/phone/{phoneNumber}")
    @SecurityRequirements({})
    @Operation(summary = "My tickets by phone number (public)",
            description = "Returns the CONFIRMED bookings for a phone number as a customer ticket "
                    + "wallet — each entry carrying its event (title, venue, start/end in UTC), the "
                    + "scannable per-seat QR codes, and a server-decided `window` of UPCOMING / LIVE "
                    + "/ PAST. PENDING and CANCELLED bookings are excluded, so an entry appears only "
                    + "once it is paid for.\n\n"
                    + "**Filtering**: `?filter=UPCOMING|LIVE|PAST` (case-insensitive). `FUTURE` and "
                    + "`PRESENT` are accepted as aliases for `UPCOMING` and `LIVE`. Omit the "
                    + "parameter — or pass `ALL` — for everything.\n\n"
                    + "**Do not recompute `window` on the device.** It is decided server-side in UTC; "
                    + "a device with a wrong clock or timezone would file a live event under PAST and "
                    + "hide the QR the customer is at the gate trying to show.\n\n"
                    + "**Ordering**: live events first, then upcoming soonest-first, then past "
                    + "most-recent-first.\n\n"
                    + "**Unknown number returns an empty list, not a 404** — a 404/200 split would "
                    + "itself confirm whether a given number has ever bought a ticket.\n\n"
                    + "No authentication today; a phone-number-scoped credential is planned before "
                    + "production. Rate-limited per IP at the gateway.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Tickets returned (empty list if the number has no confirmed bookings)",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = CustomerTicketDTO.class),
                            examples = @ExampleObject(name = "My tickets", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Tickets retrieved successfully",
                                      "data": [
                                        {
                                          "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                          "confirmationNumber": "INN-20260502-AB12CD",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "eventTitle": "Harare Jazz Festival",
                                          "venue": "Harare International Conference Centre",
                                          "startDateTime": "2026-09-12T16:00:00Z",
                                          "endDateTime": "2026-09-12T22:00:00Z",
                                          "window": "UPCOMING",
                                          "live": false,
                                          "totalAmount": 100.00,
                                          "currency": "USD",
                                          "items": [
                                            {
                                              "seatId": "11111111-2222-3333-4444-555555555555",
                                              "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                              "categoryName": "VIP",
                                              "rowLabel": "A",
                                              "seatNumber": 12,
                                              "priceAtBooking": 100.00,
                                              "ticketNumber": "20260502-3FQ7M-X9K2D",
                                              "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                            }
                                          ],
                                          "createdAt": "2026-05-02T15:45:00Z"
                                        }
                                      ]
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200 (empty)",
                    description = "Number has no confirmed bookings — an empty list, never a 404",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Tickets retrieved successfully",
                                      "data": []
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Unrecognised filter value",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Unknown filter 'SOON'. Use UPCOMING (or FUTURE), LIVE (or PRESENT), PAST, or ALL.",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "Per-IP rate limit exceeded at the gateway",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "429 TOO_MANY_REQUESTS", "message": "Too many requests", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<List<CustomerTicketDTO>>> getMyTicketsPublic(
            @PathVariable String phoneNumber,
            @RequestParam(value = "filter", required = false) String filter) {
        TicketWindow window = parseTicketFilter(filter);
        // Canonicalise the same way createBooking stores it, so a customer who
        // types 07... matches rows stored as +2637...
        String normalized = normalizePhone(phoneNumber);
        String lookupPhone = normalized != null ? normalized : phoneNumber;
        log.debug("GET /bookings/public/phone/{} filter={}", MsisdnMasking.mask(lookupPhone), window);
        // no-store, for the same reason as the public lookup by id AND one more:
        // an unauthenticated GET keyed only by URL is trivially cacheable, and a
        // shared cache holding one customer's tickets — QR codes included —
        // could serve them to the next caller of the same URL.
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Tickets retrieved successfully",
                        bookingService.getPublicTicketsByPhoneNumber(lookupPhone, window)));
    }

    /**
     * The signed-in twin of {@link #getMyTicketsPublic}: the same ticket wallet,
     * for the phone on the caller's own token. There is no phone in the path, so
     * it cannot be pointed at another number. It is what lets
     * {@code /bookings/public/phone/**} close.
     */
    @GetMapping("/me/tickets")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "My tickets (signed in)",
            description = "The ticket wallet of the phone on the caller's session: the same shape, "
                    + "filter and order as `GET /bookings/public/phone/{phoneNumber}`, which it replaces. "
                    + "CONFIRMED bookings only, each with its event (title, venue, start/end), the "
                    + "scannable per-seat QR codes and a server-decided `window` of UPCOMING / LIVE / PAST.\n\n"
                    + "**Filtering**: `?filter=UPCOMING|LIVE|PAST` (case-insensitive); `FUTURE` and "
                    + "`PRESENT` are aliases. Omit it, or pass `ALL`, for everything.\n\n"
                    + "**Ordering**: live events first, then upcoming soonest-first, then past "
                    + "most-recent-first.\n\n"
                    + "The phone comes from the token, never the request. A session with no phone (a "
                    + "staff sign-in, for example) is a `400`. A number with no confirmed bookings is "
                    + "an empty list.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Tickets returned (empty list if the phone has no confirmed bookings)",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = CustomerTicketDTO.class),
                            examples = @ExampleObject(name = "My tickets", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Tickets retrieved successfully",
                                      "data": [
                                        {
                                          "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                          "confirmationNumber": "INN-20260502-AB12CD",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "eventTitle": "Harare Jazz Festival",
                                          "venue": "Harare International Conference Centre",
                                          "startDateTime": "2026-09-12T16:00:00Z",
                                          "endDateTime": "2026-09-12T22:00:00Z",
                                          "window": "UPCOMING",
                                          "live": false,
                                          "totalAmount": 100.00,
                                          "currency": "USD",
                                          "items": [
                                            {
                                              "seatId": "11111111-2222-3333-4444-555555555555",
                                              "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                              "categoryName": "VIP",
                                              "rowLabel": "A",
                                              "seatNumber": 12,
                                              "priceAtBooking": 100.00,
                                              "ticketNumber": "20260502-3FQ7M-X9K2D",
                                              "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                            }
                                          ],
                                          "createdAt": "2026-05-02T15:45:00Z"
                                        }
                                      ]
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "The session carries no phone number, or the filter is unknown",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "No phone on the session", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Your session has no phone number. Sign in with your phone to see your tickets.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Unknown filter", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Unknown filter 'SOON'. Use UPCOMING (or FUTURE), LIVE (or PRESENT), PAST, or ALL.",
                                              "data": null
                                            }
                                            """)})),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "No token, or an invalid one",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "401 UNAUTHORIZED", "message": "Invalid token", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<List<CustomerTicketDTO>>> getMyTickets(
            @RequestParam(value = "filter", required = false) String filter,
            Authentication authentication) {
        TicketWindow window = parseTicketFilter(filter);
        String phone = normalizePhone(extractProvenPhone(authentication));
        if (phone == null) {
            throw new BadRequestException(
                    "Your session has no phone number. Sign in with your phone to see your tickets.");
        }
        log.debug("GET /bookings/me/tickets phone={} filter={}", MsisdnMasking.mask(phone), window);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Tickets retrieved successfully",
                        bookingService.getPublicTicketsByPhoneNumber(phone, window)));
    }

    /**
     * Resolve the {@code filter} query parameter to a {@link TicketWindow}, or
     * null for "all buckets".
     *
     * <p>Parsed here rather than binding {@code TicketWindow} directly on the
     * parameter for two reasons: Spring's enum conversion failure surfaces as an
     * opaque {@code MethodArgumentTypeMismatchException} that names the Java
     * type rather than the valid values, and the app was specified in
     * PAST/PRESENT/FUTURE vocabulary — accepting both spellings costs a line and
     * removes a whole class of "why is this 400" round-trip.
     */
    private TicketWindow parseTicketFilter(String filter) {
        if (filter == null || filter.isBlank() || "ALL".equalsIgnoreCase(filter.trim())) {
            return null;
        }
        String value = filter.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (value) {
            case "UPCOMING", "FUTURE" -> TicketWindow.UPCOMING;
            case "LIVE", "PRESENT" -> TicketWindow.LIVE;
            case "PAST" -> TicketWindow.PAST;
            default -> throw new BadRequestException("Unknown filter '" + filter.trim()
                    + "'. Use UPCOMING (or FUTURE), LIVE (or PRESENT), PAST, or ALL.");
        };
    }

    /**
     * Service-to-service read of a booking by id — used by payment-service to
     * resolve {@code totalAmount} + {@code phoneNumber} before issuing an
     * InnBucks payment code. Distinct from the customer {@code GET /{id}}
     * above, which scopes by the JWT's owner: this path carries NO customer
     * JWT (it must work for GUEST bookings too), so ownership is not checked —
     * the trust boundary is the shared {@code X-Internal-Token}.
     *
     * <p>"Internal endpoints — three files agree": controller checks the token
     * (here), {@code SecurityConfig} permits {@code GET /bookings/internal/**}
     * (so Spring Security doesn't 401 before this runs), and the gateway's
     * {@code booking-internal-deny} route blocks the path at the edge.
     */
    @GetMapping("/internal/{id}")
    @SecurityRequirements()
    @Operation(summary = "Get booking by id (internal S2S)",
            description = "Service-to-service read for payment-service — resolves a booking's "
                    + "totalAmount + phoneNumber before issuing an InnBucks payment code, and works for "
                    + "guest bookings (no customer JWT). Authenticated with the shared X-Internal-Token; "
                    + "ownership is not checked; denied at the gateway edge.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Booking returned"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing or invalid X-Internal-Token"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Booking not found")
    })
    public ResponseEntity<ApiResult<BookingResponseDTO>> getBookingByIdInternal(
            @PathVariable UUID id,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken
    ) {
        if (!authorizedInternal(internalToken)) {
            log.warn("Unauthorized GET /bookings/internal/{} — missing or wrong X-Internal-Token", id);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.<BookingResponseDTO>builder()
                            .code("401 UNAUTHORIZED")
                            .message("Missing or invalid X-Internal-Token")
                            .data(null)
                            .build());
        }
        log.info("GET /bookings/internal/{} (S2S)", id);
        return ResponseEntity.ok(ApiResult.ok("Booking retrieved successfully",
                bookingService.getBookingForService(id)));
    }

    /**
     * S2S: payment-service extends the seat hold to outlive the payment
     * instrument it is about to mint (hold 5 min vs code 10 min was the
     * paid-but-no-ticket gap), and the call stamps the booking's payment
     * window. Same internal-token discipline as the GET above; 409 when the
     * booking is no longer PENDING, the hold asked for is past a cap, or the
     * event's ticket sales have closed — the caller refuses the payment before
     * any money moves.
     */
    @org.springframework.web.bind.annotation.PatchMapping("/internal/{id}/extend-hold")
    @SecurityRequirements()
    @Operation(summary = "Extend seat hold (internal S2S)",
            description = "payment-service calls this before minting EVERY payment instrument (InnBucks code, "
                    + "EcoCash prompt, card checkout) so the hold provably outlives it. Locks the booking row. "
                    + "Never shortens a hold (expiresAt = max(expiresAt, holdUntil)), and records the payment "
                    + "window (paymentOpenUntil = max(paymentOpenUntil, holdUntil)), during which the customer "
                    + "cancel is refused. A PENDING hold whose expiresAt has passed but which the expiry sweep "
                    + "has not cancelled is extended.\n\n"
                    + "Two caps, both REFUSED with a 409 and never clamped (a hold clamped short under a live "
                    + "instrument is a payment that lands with no ticket): holdUntil more than "
                    + "app.booking.max-hold-extension (PT45M) from now, and holdUntil past the booking's "
                    + "createdAt + app.booking.max-total-hold (PT60M).\n\n"
                    + "No payment may START once the event's ticket sales have closed (event-service V22): a "
                    + "PENDING booking's sales window is asked first, with no transaction open, and SALES_CLOSED "
                    + "or EVENT_ENDED is refused with that errorCode. A payment started before the cut-off is "
                    + "honoured (confirm never asks). When event-service cannot answer, the hold is extended "
                    + "(counted on booking.hold.sales_window_unchecked).\n\n"
                    + "Authenticated with the shared X-Internal-Token; denied at the gateway edge.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Hold extended (or already long enough)"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing or invalid X-Internal-Token",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Bad internal token", value = EXAMPLE_BAD_INTERNAL_TOKEN))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Booking not found",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Unknown booking", value = EXAMPLE_NOT_FOUND))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "The id is not a UUID, or holdUntil is missing, unreadable or in the past",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Malformed id", value = EXAMPLE_BAD_ID),
                            @ExampleObject(name = "Unreadable holdUntil (not a date-time, or not a string)",
                                    value = EXAMPLE_UNREADABLE_HOLD_UNTIL),
                            @ExampleObject(name = "Missing holdUntil", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "holdUntil": "holdUntil is required" } }
                                    """),
                            @ExampleObject(name = "holdUntil in the past", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "holdUntil": "holdUntil must be in the future" } }
                                    """),
                            @ExampleObject(name = "Body is JSON but not one object (e.g. an array)", value = EXAMPLE_NOT_AN_OBJECT)
                    })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
                    description = "Booking not PENDING (paid, or cancelled — by the expiry sweep too, which this "
                            + "call waits for when it holds the row), the hold asked for is past a cap (more "
                            + "than 45 minutes from now, or past 60 minutes from the booking), or the event's "
                            + "ticket sales have closed (data.errorCode SALES_CLOSED, or EVENT_ENDED once it is "
                            + "over). Nothing was written; refuse the payment either way.",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Not PENDING", value = EXAMPLE_HOLD_NOT_EXTENDABLE),
                            @ExampleObject(name = "Past a hold cap (60 min from booking, or 45 min from now)",
                                    value = EXAMPLE_HOLD_CAP_REACHED),
                            @ExampleObject(name = "Ticket sales have closed (SALES_CLOSED)",
                                    value = EXAMPLE_HOLD_SALES_CLOSED),
                            @ExampleObject(name = "The event has ended (EVENT_ENDED)", value = EXAMPLE_EVENT_ENDED)
                    }))
    })
    public ResponseEntity<ApiResult<BookingResponseDTO>> extendHoldInternal(
            @PathVariable UUID id,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @Valid @RequestBody ExtendHoldRequestDTO request
    ) {
        if (!authorizedInternal(internalToken)) {
            log.warn("Unauthorized PATCH /bookings/internal/{}/extend-hold — missing or wrong X-Internal-Token", id);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.<BookingResponseDTO>builder()
                            .code("401 UNAUTHORIZED")
                            .message("Missing or invalid X-Internal-Token")
                            .data(null)
                            .build());
        }
        if (request == null || request.getHoldUntil() == null) {
            return ResponseEntity.badRequest()
                    .body(ApiResult.<BookingResponseDTO>builder()
                            .code("400 BAD_REQUEST")
                            .message("holdUntil is required")
                            .data(null)
                            .build());
        }
        log.info("PATCH /bookings/internal/{}/extend-hold holdUntil={} (S2S)", id, request.getHoldUntil());
        return ResponseEntity.ok(ApiResult.ok("Seat hold extended",
                bookingService.extendHold(id, request.getHoldUntil())));
    }

    private static boolean hasRole(Authentication authentication, String role) {
        if (authentication == null) return false;
        return authentication.getAuthorities().stream()
                .anyMatch(a -> role.equals(a.getAuthority()));
    }

    private static boolean hasAnyRole(Authentication authentication, String... roles) {
        for (String role : roles) {
            if (hasRole(authentication, role)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Canonicalise a phone number to E.164 the same way createBooking does
     * before storage, so an ownership compare and a lookup both use the stored
     * form. Returns null for a null/blank/unparseable value (callers fail
     * closed on null on the security path).
     */
    private String normalizePhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return com.innbucks.bookingservice.util.MsisdnValidator
                .normalizeToE164(raw, deploymentCountry)
                .orElse(null);
    }

    @GetMapping("/by-category/{categoryId}")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_OFFICER','PRODUCT_MANAGER')")
    @Operation(
            summary = "List bookings by seat category",
            description = "Analytics endpoint. Returns one row per booked seat in the given category, " +
                    "including who bought it and when. Includes CANCELLED bookings — filter client-side if you need " +
                    "to exclude them. Restricted to EVENT_ORGANIZER because it exposes customer emails.\n\n" +
                    "**Who is coming (V22):** every row carries the purchaser's `customerName`, and — when the purchaser " +
                    "named a guest for that ticket — `attendeeName`/`attendeeEmail`/`attendeePhone`. `holderName` is " +
                    "the attendee if named, else the purchaser: print that for a guest list. `paymentMethod` / " +
                    "`paymentMethodLabel` (V29): how the booking was paid, absent when not recorded.\n\n" +
                    "**Ticket numbers are the gate credential**, so `ticketNumber` here is always masked " +
                    "(`20260502-*****-**K2D`). `bookingItemId` addresses a ticket for the attendee edit."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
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
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated but not EVENT_ORGANIZER")
    })
    public ResponseEntity<ApiResult<List<CategoryBookingDTO>>> getBookingsByCategory(
            @PathVariable UUID categoryId,
            Authentication authentication) {
        UUID requesterOrganizerUuid = com.innbucks.bookingservice.security.AuthenticatedCaller
                .organizerUuid(authentication);
        boolean isAdmin = AuthenticatedCaller.isPlatformStaff(authentication);
        log.debug("GET /bookings/by-category/{} requesterOrganizerUuid={} isAdmin={}",
                categoryId, requesterOrganizerUuid, isAdmin);
        return ResponseEntity.ok(ApiResult.ok("Bookings retrieved successfully",
                bookingService.getBookingsByCategory(categoryId, requesterOrganizerUuid, isAdmin)));
    }

    @GetMapping("/by-event/{eventId}")
    @PreAuthorize("hasAnyRole('EVENT_ORGANIZER','SUPER_ADMIN','PRODUCT_OFFICER','PRODUCT_MANAGER')")
    @Operation(
            summary = "List bookings by event",
            description = "Analytics endpoint. Returns one row per booked seat across every category " +
                    "in the given event. Includes CANCELLED bookings — caller filters. " +
                    "Used by seat-service to build event-level analytics in a single round-trip. " +
                    "Restricted to EVENT_ORGANIZER because it exposes customer emails.\n\n" +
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
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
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
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated but not EVENT_ORGANIZER")
    })
    public ResponseEntity<ApiResult<List<CategoryBookingDTO>>> getBookingsByEvent(
            @PathVariable UUID eventId,
            @io.swagger.v3.oas.annotations.Parameter(description = "One ticket number a customer reads out "
                    + "(any case, dashes optional). Returns that ticket's row only, or an empty list.",
                    example = "20260502-3fq7m-x9k2d")
            @RequestParam(required = false) String ticketNumber,
            @io.swagger.v3.oas.annotations.Parameter(description = "An assigned number (V34), e.g. a bib "
                    + "(any case). Returns the rows of the tickets that carry it — one per category that has "
                    + "it — or an empty list.", example = "T014")
            @RequestParam(required = false) String assignedNumber,
            Authentication authentication) {
        UUID requesterOrganizerUuid = com.innbucks.bookingservice.security.AuthenticatedCaller
                .organizerUuid(authentication);
        boolean isAdmin = AuthenticatedCaller.isPlatformStaff(authentication);
        boolean search = ticketNumber != null;
        log.debug("GET /bookings/by-event/{} requesterOrganizerUuid={} isAdmin={} search={}",
                eventId, requesterOrganizerUuid, isAdmin, search || assignedNumber != null);
        if (assignedNumber != null && !search) {
            return ResponseEntity.ok(ApiResult.ok("Bookings retrieved successfully",
                    bookingService.findInEventByAssignedNumber(eventId, assignedNumber, requesterOrganizerUuid,
                            isAdmin)));
        }
        if (search) {
            return ResponseEntity.ok(ApiResult.ok("Bookings retrieved successfully",
                    bookingService.findInEventByTicketNumber(eventId, ticketNumber, requesterOrganizerUuid, isAdmin)));
        }
        return ResponseEntity.ok(ApiResult.ok("Bookings retrieved successfully",
                bookingService.getBookingsByEvent(eventId, requesterOrganizerUuid, isAdmin)));
    }

    // A01: internal-only. Moved under /bookings/internal/** and gated by the
    // shared X-Internal-Token so an anonymous internet caller can no longer
    // enumerate active booking/sales counts per arbitrary eventId. The
    // gateway's booking-internal-deny route blocks /bookings/internal/** at the
    // edge; SecurityConfig permits it at the Spring layer; the token check here
    // is the actual trust boundary (the three-files-agree pattern). Called by
    // event-service's BookingGateway with X-Internal-Token (service identity,
    // never a user JWT) — public availability display still works because
    // event-service, not the browser, makes this call.
    @GetMapping("/internal/active-counts")
    @SecurityRequirements()
    @Operation(
            summary = "Active booking item counts per event (internal, S2S)",
            description = "Internal endpoint used by event-service to compute `availableTickets` " +
                    "(`totalCapacity − count`). Authenticated with the shared X-Internal-Token; denied " +
                    "at the gateway edge. Returns one row per supplied eventId that has at least " +
                    "one PENDING or CONFIRMED booking item; eventIds with no active bookings are absent " +
                    "from the response. CANCELLED bookings are excluded so released seats free up capacity."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Counts returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = EventActiveCountDTO.class),
                            examples = @ExampleObject(name = "Active counts", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Active booking counts retrieved successfully",
                                      "data": [
                                        { "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6", "count": 42 },
                                        { "eventId": "9b1c5d2e-8f3a-4b1c-a4d2-1e2c5d4f8a3b", "count": 7 }
                                      ]
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401", description = "Missing or invalid X-Internal-Token")
    })
    public ResponseEntity<ApiResult<List<EventActiveCountDTO>>> getActiveCounts(
            @RequestParam("eventIds") List<UUID> eventIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        if (!authorizedInternal(internalToken)) {
            log.warn("Unauthorized GET /bookings/internal/active-counts — missing or wrong X-Internal-Token");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.<List<EventActiveCountDTO>>builder()
                            .code("401 UNAUTHORIZED")
                            .message("Missing or invalid X-Internal-Token")
                            .data(null)
                            .build());
        }
        log.debug("GET /bookings/internal/active-counts eventIds={} (S2S)", eventIds);
        return ResponseEntity.ok(ApiResult.ok("Active booking counts retrieved successfully",
                bookingService.getActiveItemCountsByEvents(eventIds)));
    }

    // A01: internal-only (see /internal/active-counts above). Gated by
    // X-Internal-Token; called by seat-service's BookingServiceClient for the
    // public category/availability listings (service identity, not a user JWT,
    // so anonymous public browsing still resolves availability).
    @GetMapping("/internal/categories/active-counts")
    @SecurityRequirements()
    @Operation(
            summary = "Active booking item counts per category (internal, S2S)",
            description = "Internal endpoint used by seat-service to compute a live `availableSeats` " +
                    "per seat category (`totalSeats − count`). Authenticated with the shared " +
                    "X-Internal-Token; denied at the gateway edge. Returns one row per supplied categoryId " +
                    "that has at least one PENDING or CONFIRMED booking item; categoryIds with no active " +
                    "bookings are absent from the response (the caller reads them as full capacity). " +
                    "CANCELLED bookings are excluded so released holds free capacity immediately."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Counts returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CategoryActiveCountDTO.class),
                            examples = @ExampleObject(name = "Active category counts", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Active category counts retrieved successfully",
                                      "data": [
                                        { "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11", "count": 37 },
                                        { "categoryId": "9e2c5b4f-2d1f-4a28-8b1c-2e5c8a7b6d22", "count": 12 }
                                      ]
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401", description = "Missing or invalid X-Internal-Token")
    })
    public ResponseEntity<ApiResult<List<CategoryActiveCountDTO>>> getCategoryActiveCounts(
            @RequestParam("categoryIds") List<UUID> categoryIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        if (!authorizedInternal(internalToken)) {
            log.warn("Unauthorized GET /bookings/internal/categories/active-counts — missing or wrong X-Internal-Token");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.<List<CategoryActiveCountDTO>>builder()
                            .code("401 UNAUTHORIZED")
                            .message("Missing or invalid X-Internal-Token")
                            .data(null)
                            .build());
        }
        log.debug("GET /bookings/internal/categories/active-counts categoryIds={} (S2S)", categoryIds);
        return ResponseEntity.ok(ApiResult.ok("Active category counts retrieved successfully",
                bookingService.getActiveItemCountsByCategories(categoryIds)));
    }

    // Internal-only, the same trio as categories/active-counts: X-Internal-Token
    // checked here, GET /bookings/internal/** permitted in SecurityConfig, and
    // the gateway's booking-internal-deny route. seat-service shows each price
    // tier's sold / remaining from it.
    @GetMapping("/internal/categories/tier-counts")
    @SecurityRequirements()
    @Operation(
            summary = "Active tickets per price tier (internal, S2S)",
            description = "Internal endpoint used by seat-service to show each price tier's `sold` and " +
                    "`remaining`. Authenticated with the shared X-Internal-Token; denied at the gateway edge. " +
                    "One row per (categoryId, priceTierId) with at least one PENDING or CONFIRMED ticket " +
                    "(`count`) or one refunded after payment (`refunded`: CANCELLED by an admin reversal); " +
                    "full-price tickets and tiers with neither are absent. A tier whose refunds do not reopen " +
                    "its places counts `count + refunded` against its quantity. Display only: a booking " +
                    "counts its tiers itself, under the category's stock lock."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Counts returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CategoryTierCountDTO.class),
                            examples = @ExampleObject(name = "Tier counts", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Price tier counts retrieved successfully",
                                      "data": [
                                        { "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                          "priceTierId": "6c1e2d3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", "count": 37, "refunded": 2 }
                                      ]
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401", description = "Missing or invalid X-Internal-Token",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Bad token", value = """
                                    { "code": "401 UNAUTHORIZED", "message": "Missing or invalid X-Internal-Token", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<List<CategoryTierCountDTO>>> getCategoryTierCounts(
            @RequestParam("categoryIds") List<UUID> categoryIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        if (!authorizedInternal(internalToken)) {
            log.warn("Unauthorized GET /bookings/internal/categories/tier-counts — missing or wrong X-Internal-Token");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.<List<CategoryTierCountDTO>>builder()
                            .code("401 UNAUTHORIZED")
                            .message("Missing or invalid X-Internal-Token")
                            .data(null)
                            .build());
        }
        log.debug("GET /bookings/internal/categories/tier-counts categoryIds={} (S2S)", categoryIds);
        return ResponseEntity.ok(ApiResult.ok("Price tier counts retrieved successfully",
                bookingService.getActiveTierCountsByCategories(categoryIds)));
    }

    @GetMapping("/internal/categories/add-on-counts")
    @SecurityRequirements()
    @Operation(
            summary = "Add-ons held or sold per category (internal, S2S)",
            description = "Internal endpoint seat-service uses to show each add-on's `sold` and `remaining` "
                    + "(V33): add-ons on tickets of bookings that are not CANCELLED, per category and add-on. An "
                    + "add-on with none is absent. Display only: the limit is enforced at booking from this same "
                    + "count, taken under the category's stock lock. Requires X-Internal-Token; denied at the edge.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Counts returned",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "200 OK",
                              "message": "Add-on counts retrieved successfully",
                              "data": [
                                { "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11", "addOnId": "a1b2c3d4-0e1f-4a2b-8c3d-4e5f6a7b8c01", "count": 12 },
                                { "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11", "addOnId": "a1b2c3d4-0e1f-4a2b-8c3d-4e5f6a7b8c02", "count": 30 }
                              ]
                            }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing or invalid X-Internal-Token",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "401 UNAUTHORIZED", "message": "Missing or invalid X-Internal-Token", "data": null }
                            """)))
    })
    public ResponseEntity<ApiResult<List<java.util.Map<String, Object>>>> getCategoryAddOnCounts(
            @RequestParam("categoryIds") List<UUID> categoryIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        if (!authorizedInternal(internalToken)) {
            log.warn("Unauthorized GET /bookings/internal/categories/add-on-counts — missing or wrong X-Internal-Token");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.<List<java.util.Map<String, Object>>>builder()
                            .code("401 UNAUTHORIZED")
                            .message("Missing or invalid X-Internal-Token")
                            .data(null)
                            .build());
        }
        return ResponseEntity.ok(ApiResult.ok("Add-on counts retrieved successfully",
                bookingService.getActiveAddOnCountsByCategories(categoryIds)));
    }

    @GetMapping("/confirmation/{number}")
    @Operation(summary = "Lookup by confirmation number",
            description = "Authenticated, owner-scoped lookup of a booking by its confirmation number. " +
                    "A CUSTOMER may only retrieve a booking they own — the booking's email or phone must " +
                    "match the identity on their JWT; a non-owner receives 404 (never 403), so the endpoint " +
                    "does not confirm whether a given confirmation number exists to someone who doesn't own it. " +
                    "An EVENT_ORGANIZER may also look up bookings of their OWN events, for support; any other " +
                    "booking is the same 404. Platform staff (SUPER_ADMIN, PRODUCT_OFFICER, PRODUCT_MANAGER) " +
                    "may look up any booking. The buyer gets the full booking with each ticket's QR and whole " +
                    "`ticketNumber`; an organizer or staff gets every `ticketNumber` masked " +
                    "(`20260502-*****-**K2D`) and no QR.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Booking returned: the caller owns it, organizes its event, or is platform staff",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BookingResponseDTO.class),
                            examples = @ExampleObject(name = "Booking by confirmation number", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Booking retrieved successfully",
                                      "data": {
                                        "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "userEmail": "alice@example.com",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "confirmationNumber": "INN-20260502-AB12CD",
                                        "status": "CONFIRMED",
                                        "totalAmount": 100.00,
                                        "currency": "USD",
                                        "items": [
                                          {
                                            "seatId": "11111111-2222-3333-4444-555555555555",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "A",
                                            "seatNumber": 12,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": "20260502-3FQ7M-X9K2D",
                                            "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                          }
                                        ],
                                        "createdAt": "2026-05-02T15:45:00",
                                        "updatedAt": "2026-05-02T15:50:00"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "401 UNAUTHORIZED", "message": "Invalid token", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Confirmation number not found, or the caller neither owns this booking nor "
                            + "organizes its event",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "404 NOT_FOUND", "message": "Booking not found", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<BookingResponseDTO>> getByConfirmationNumber(
            @PathVariable String number,
            Authentication authentication) {
        String callerEmail = authentication.getName();
        String callerPhone = normalizePhone(extractProvenPhone(authentication));
        // Only platform staff read every booking. An organizer is scoped to the
        // events they own, by the booking's own tenantUserUuid.
        boolean isAdmin = AuthenticatedCaller.isPlatformStaff(authentication);
        UUID organizerUuid = hasRole(authentication, "ROLE_EVENT_ORGANIZER")
                ? AuthenticatedCaller.organizerUuid(authentication) : null;
        log.debug("GET /bookings/confirmation/{} isAdmin={}", number, isAdmin);
        return ResponseEntity.ok(ApiResult.ok("Booking retrieved successfully",
                bookingService.getByConfirmationNumber(number, callerEmail, callerPhone, isAdmin, organizerUuid)));
    }

    @GetMapping("/phone/{phoneNumber}")
    @Operation(
            summary = "Lookup bookings by phone number",
            description = "Authenticated, owner-scoped. Returns the CONFIRMED bookings attached to the given " +
                    "phone number, most recent first — i.e. the customer's paid, valid tickets. A CUSTOMER may " +
                    "only query THEIR OWN phone number: the path value (normalised to E.164) must equal the " +
                    "phone claim on their JWT, otherwise the call is rejected with 403. An EVENT_ORGANIZER may " +
                    "query any number for support but gets only the bookings of their OWN events (all of " +
                    "them for their own number). Platform staff (SUPER_ADMIN, PRODUCT_OFFICER, " +
                    "PRODUCT_MANAGER) get every booking for the number. PENDING (awaiting-payment) and CANCELLED " +
                    "bookings are excluded, so a booking only appears here once payment is confirmed. Returns " +
                    "an empty list if no confirmed bookings exist for that phone. To track an in-flight booking " +
                    "through payment, poll GET /bookings/view/{viewToken} instead (the viewToken is on the create response): it surfaces the " +
                    "PENDING booking and flips to CONFIRMED when the InnBucks code is approved. For the caller's " +
                    "own number the tickets carry their whole `ticketNumber` and QR; for anyone else's (an " +
                    "organizer, staff) every `ticketNumber` is masked (`20260502-*****-**K2D`) and `qrCode` is null."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Bookings returned (may be empty): the caller's own phone, an organizer's own "
                            + "events, or everything for platform staff",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BookingResponseDTO.class),
                            examples = @ExampleObject(name = "Bookings by phone", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Bookings retrieved successfully",
                                      "data": [
                                        {
                                          "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                          "userEmail": "alice@example.com",
                                          "phoneNumber": "+254700000000",
                                          "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "confirmationNumber": "INN-20260502-AB12CD",
                                          "status": "CONFIRMED",
                                          "totalAmount": 100.00,
                                          "currency": "USD",
                                          "items": [
                                            {
                                              "seatId": "11111111-2222-3333-4444-555555555555",
                                              "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                              "categoryName": "VIP",
                                              "rowLabel": "A",
                                              "seatNumber": 12,
                                              "priceAtBooking": 100.00,
                                              "ticketNumber": "20260502-3FQ7M-X9K2D",
                                              "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                            }
                                          ],
                                          "createdAt": "2026-05-02T15:45:00",
                                          "updatedAt": "2026-05-02T15:50:00",
                                          "expiresAt": null
                                        }
                                      ]
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "401 UNAUTHORIZED", "message": "Invalid token", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "A CUSTOMER querying a phone number other than the one on their JWT, or an "
                            + "EVENT_ORGANIZER token with no organizer id (sign in again)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "Forbidden - insufficient role", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<List<BookingResponseDTO>>> getBookingsByPhoneNumber(
            @PathVariable String phoneNumber,
            Authentication authentication) {
        // Only platform staff read every booking for any number. An organizer
        // reads any number too, but only the bookings of events they own.
        boolean isAdmin = AuthenticatedCaller.isPlatformStaff(authentication);
        boolean organizer = hasRole(authentication, "ROLE_EVENT_ORGANIZER");
        // Canonicalise the requested number to E.164 the same way createBooking
        // stores it, so the ownership compare and the lookup both use the stored
        // form (a customer may enter their number in local 07... form).
        String normalizedRequested = normalizePhone(phoneNumber);
        // A null on either side (unparseable path value, or a token with no
        // phone claim) is not the caller's own number.
        String callerPhone = normalizePhone(extractProvenPhone(authentication));
        boolean ownPhone = normalizedRequested != null && normalizedRequested.equals(callerPhone);
        if (!isAdmin && !ownPhone && !organizer) {
            // CUSTOMER: BOLA guard — may only read bookings for the phone number
            // on their own JWT. AccessDeniedException -> 403 via the security handler.
            log.warn("Phone booking lookup denied — caller phone does not match requested={}",
                    MsisdnMasking.mask(phoneNumber));
            throw new org.springframework.security.access.AccessDeniedException(
                    "You can only view bookings for your own phone number.");
        }
        // Fall back to the raw path value only when it wasn't parseable (staff
        // may legitimately query an oddly-formatted stored number); a CUSTOMER
        // never reaches here without a valid, matching normalizedRequested.
        String lookupPhone = normalizedRequested != null ? normalizedRequested : phoneNumber;
        log.debug("GET /bookings/phone/{} isAdmin={} ownPhone={}", MsisdnMasking.mask(lookupPhone), isAdmin, ownPhone);
        if (isAdmin || ownPhone) {
            // Staff reading someone else's number get it as staff: masked, no QR.
            return ResponseEntity.ok(ApiResult.ok("Bookings retrieved successfully",
                    bookingService.getActiveByPhoneNumber(lookupPhone, ownPhone)));
        }
        UUID organizerUuid = AuthenticatedCaller.organizerUuid(authentication);
        if (organizerUuid == null) {
            log.warn("Phone booking lookup refused: organizer token carries no organizerUuid");
            throw new org.springframework.security.access.AccessDeniedException(
                    "Your session is missing organizer information. Please sign in again.");
        }
        return ResponseEntity.ok(ApiResult.ok("Bookings retrieved successfully",
                bookingService.getActiveByPhoneNumberForOrganizer(lookupPhone, organizerUuid)));
    }

    @PatchMapping("/{id}/cancel")
    @Operation(summary = "Cancel booking", description = """
            Cancels a PENDING booking before payment confirmation and returns its tickets to sale. Only the
            booking's owner or a SUPER_ADMIN may cancel it.

            **Refused while a payment may still land** (409, `data.errorCode: PAYMENT_IN_PROGRESS`): every time
            payment-service starts a payment it records how long that payment stays payable (code 13 min,
            EcoCash 10 min, card 33 min, never past 60 min from the booking). Cancelling inside that window
            would release tickets the payment is about to pay for. `data.retryAfterSeconds` is how long until
            the window closes; until then the buyer can complete the payment, and if they don't, the booking
            is released automatically when its hold expires.

            **Known limitation:** payment-service records the window BEFORE it creates the instrument, so a
            card checkout that then failed to start still blocks the cancel for up to 33 minutes, with no
            live payment behind it. payment-service telling booking-service when an attempt has ended is the
            planned fix (D24, v1.1).

            A cancelled booking can still come back CONFIRMED if a payment for it lands afterwards and its
            tickets are still available (see `PATCH /bookings/internal/{id}/confirm`).
            """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Booking cancelled",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BookingResponseDTO.class),
                            examples = @ExampleObject(name = "Booking cancelled", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Booking cancelled successfully",
                                      "data": {
                                        "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "userEmail": "alice@example.com",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "confirmationNumber": "INN-20260502-AB12CD",
                                        "status": "CANCELLED",
                                        "totalAmount": 100.00,
                                        "currency": "USD",
                                        "items": [
                                          {
                                            "seatId": "11111111-2222-3333-4444-555555555555",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "A",
                                            "seatNumber": 12,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": "20260502-3FQ7M-X9K2D",
                                            "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                          }
                                        ],
                                        "createdAt": "2026-05-02T15:45:00",
                                        "updatedAt": "2026-05-02T16:00:00"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "The id is not a UUID",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Malformed id", value = EXAMPLE_BAD_ID))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "No or bad token", value = EXAMPLE_INVALID_JWT))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "The booking belongs to someone else (only its owner or a SUPER_ADMIN may cancel it)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Not the owner", value = EXAMPLE_FORBIDDEN))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Booking not found",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Unknown booking", value = EXAMPLE_NOT_FOUND))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "The booking is not PENDING (already paid, or already cancelled — "
                    + "including by the expiry sweep), or a payment for it may still land "
                    + "(data.errorCode PAYMENT_IN_PROGRESS; retry after data.retryAfterSeconds, or let the hold "
                    + "expire). Branch on data.errorCode, not on the message.",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Already paid", value = """
                                    { "code": "409 CONFLICT", "message": "We can't cancel this confirmed booking — payment has already been processed. Please contact support if you need a refund.", "data": null }
                                    """),
                            @ExampleObject(name = "Already cancelled", value = """
                                    { "code": "409 CONFLICT", "message": "This booking is already cancelled.", "data": null }
                                    """),
                            @ExampleObject(name = "A payment is still open", value = EXAMPLE_PAYMENT_IN_PROGRESS)
                    }))
    })
    public ResponseEntity<ApiResult<BookingResponseDTO>> cancelBooking(
            @PathVariable UUID id,
            Authentication authentication
    ) {
        String userEmail = authentication.getName();
        boolean isAdmin = hasRole(authentication, "ROLE_SUPER_ADMIN");
        log.info("PATCH /bookings/{}/cancel userEmail={} isAdmin={}", id, userEmail, isAdmin);
        return ResponseEntity.ok(ApiResult.ok("Booking cancelled successfully",
                bookingService.cancelBooking(id, userEmail, isAdmin)));
    }

    @PatchMapping("/{id}/reverse")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(
            summary = "Reverse a confirmed booking (SUPER_ADMIN only)",
            description = """
                    Reverses a **CONFIRMED** booking — admin refund, no-show, or
                    (once veengu real payment integration arrives) a money-transfer
                    failure that arrives after the booking was already CONFIRMED.

                    Calls event-service to restore the booking's consumed seats to
                    the available pool, then flips the booking to **CANCELLED**.
                    Per-booking idempotent: a successful release flips
                    `availability_released=true` on the booking row so a retried
                    reversal short-circuits the release call and never double-credits.
                    If the release call fails (event-service unreachable mid-call),
                    the booking is NOT marked CANCELLED — the admin retries the
                    same call until release succeeds.

                    Distinct from `PATCH /bookings/{id}/cancel`: cancel is for
                    PENDING (no payment processed); reverse is for CONFIRMED.

                    Requires **SUPER_ADMIN** role.
                    """
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Booking reversed",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BookingResponseDTO.class),
                            examples = @ExampleObject(name = "Booking reversed", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Booking reversed successfully",
                                      "data": {
                                        "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "userEmail": "alice@example.com",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "confirmationNumber": "INN-20260502-AB12CD",
                                        "status": "CANCELLED",
                                        "totalAmount": 100.00,
                                        "currency": "USD",
                                        "items": [
                                          {
                                            "seatId": "11111111-2222-3333-4444-555555555555",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "A",
                                            "seatNumber": 12,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": "20260502-3FQ7M-X9K2D",
                                            "qrCode": "data:image/png;base64,...(truncated)"
                                          }
                                        ],
                                        "createdAt": "2026-05-02T15:45:00",
                                        "updatedAt": "2026-05-02T16:30:00"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "The id is not a UUID",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Malformed id", value = EXAMPLE_BAD_ID))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid JWT",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "No or bad token", value = EXAMPLE_INVALID_JWT))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Caller is not a SUPER_ADMIN",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Not a SUPER_ADMIN", value = EXAMPLE_FORBIDDEN))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Booking not found",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Unknown booking", value = EXAMPLE_NOT_FOUND))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
                    description = "The booking is not CONFIRMED, or it changed while event-service was releasing its "
                            + "seats (CONCURRENT_UPDATE: nothing was written here; read it again and retry)",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Not CONFIRMED", value = """
                                    { "code": "409 CONFLICT", "message": "This booking can't be reversed at its current stage. Only CONFIRMED bookings can be reversed.", "data": null }
                                    """),
                            @ExampleObject(name = "Changed during the release", value = EXAMPLE_CONCURRENT_UPDATE)
                    })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503",
                    description = "event-service could not release the seats; nothing was written, retry the same call",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "event-service unavailable", value = EXAMPLE_DEPENDENCY_DOWN)))
    })
    public ResponseEntity<ApiResult<BookingResponseDTO>> reverseBooking(
            @PathVariable UUID id,
            Authentication authentication
    ) {
        String adminEmail = authentication.getName();
        log.info("PATCH /bookings/{}/reverse adminEmail={}", id, adminEmail);
        return ResponseEntity.ok(ApiResult.ok("Booking reversed successfully",
                bookingService.reverseConfirmedBooking(id, adminEmail)));
    }

    @PatchMapping("/internal/{id}/confirm")
    @Operation(summary = "Confirm booking (internal S2S)",
            description = "Marks a booking as confirmed — called by payment-service when a " +
                          "payment lands. Moved under /bookings/internal/** so the gateway's " +
                          "edge-deny rule blocks any public attempt (defence-in-depth on top " +
                          "of the X-Internal-Token check below).\n\n" +
                          "Confirm locks the booking row, so it waits for a concurrent confirm, cancel or " +
                          "expiry sweep and then acts on what that committed. A hold whose expiresAt has " +
                          "passed but which is still PENDING is CONFIRMED (its tickets were never released). " +
                          "A repeated confirm of a CONFIRMED booking returns it again (200).\n\n" +
                          "**A payment that lands on a CANCELLED booking resurrects it** when it was cancelled " +
                          "by the expiry sweep, by the buyer, or by a buyer release, and its tickets are still " +
                          "available: seat-service is asked (with no transaction open) whether each category " +
                          "still exists, the tickets are re-claimed under the booking row's lock, and the " +
                          "booking is CONFIRMED (200) and its tickets sent. An admin reversal, or a booking " +
                          "cancelled before this existed, is never resurrected (409). A category that has " +
                          "sold out since is a 409. seat-service unreachable is a 503 — and so, today, is a " +
                          "category the organizer has deleted: seat-service answers 404 for it, and " +
                          "booking-service's seat-service client reports any failed lookup as an outage, so " +
                          "a deleted category keeps answering 503 on every retry. payment-service keeps the " +
                          "payment and retries in every case; a 503 that never clears for one booking is " +
                          "the deleted category (ops: the ResurrectFailed runbook).")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Booking confirmed",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BookingResponseDTO.class),
                            examples = @ExampleObject(name = "Booking confirmed", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Booking confirmed successfully",
                                      "data": {
                                        "id": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "userEmail": "alice@example.com",
                                        "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "confirmationNumber": "INN-20260502-AB12CD",
                                        "status": "CONFIRMED",
                                        "totalAmount": 100.00,
                                        "currency": "USD",
                                        "items": [
                                          {
                                            "seatId": "11111111-2222-3333-4444-555555555555",
                                            "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                                            "categoryName": "VIP",
                                            "rowLabel": "A",
                                            "seatNumber": 12,
                                            "priceAtBooking": 100.00,
                                            "ticketNumber": "20260502-3FQ7M-X9K2D",
                                            "qrCode": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAQAAACX...(truncated)"
                                          }
                                        ],
                                        "createdAt": "2026-05-02T15:45:00",
                                        "updatedAt": "2026-05-02T15:50:00"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing or invalid X-Internal-Token",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Bad internal token", value = EXAMPLE_BAD_INTERNAL_TOKEN))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Booking not found",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Unknown booking", value = EXAMPLE_NOT_FOUND))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
                    description = "The booking is CANCELLED and cannot come back: reversed by an admin, cancelled "
                            + "before cancel reasons were recorded, or resurrectable but one of its categories "
                            + "has sold out since (nothing was claimed). A deleted category is NOT this 409 "
                            + "today; it is the 503 below. A concurrent confirm is not a 409 either: confirm "
                            + "waits for the row lock and then gets the CONFIRMED replay (200).",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Cannot be confirmed (e.g. an admin reversed it)",
                                    value = EXAMPLE_NOT_PENDING))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503",
                    description = "A cancelled booking would be resurrected, but seat-service could not be asked "
                            + "whether its categories still exist — or one of them has been deleted (seat-service's "
                            + "404 for it reaches booking-service as the same lookup failure). Nothing was "
                            + "written; retry.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "seat-service unavailable",
                                    value = EXAMPLE_SEAT_SERVICE_DOWN))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "The id is not a UUID, the body is unreadable, or the amounts are refused",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Malformed id", value = EXAMPLE_BAD_ID),
                            @ExampleObject(name = "Unreadable amount", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "cashAmount": "Must be a number." } }
                                    """),
                            @ExampleObject(name = "Body is JSON but not one object (e.g. an array)", value = EXAMPLE_NOT_AN_OBJECT),
                            @ExampleObject(name = "Paying with points", value = """
                                    { "code": "400 BAD_REQUEST", "message": "Paying for tickets with loyalty points isn't available.", "data": null }
                                    """)
                    }))
    })
    public ResponseEntity<ApiResult<BookingResponseDTO>> confirmBooking(
            @PathVariable UUID id,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @Valid @RequestBody(required = false) ConfirmBookingRequestDTO request
    ) {
        if (!authorizedInternal(internalToken)) {
            log.warn("Unauthorized PATCH /bookings/{}/confirm — missing or wrong X-Internal-Token", id);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.<BookingResponseDTO>builder()
                            .code("401 UNAUTHORIZED")
                            .message("Missing or invalid X-Internal-Token")
                            .data(null)
                            .build());
        }
        log.info("PATCH /bookings/{}/confirm pointsToUse={} cashAmount={}", id,
                request == null ? null : request.getPointsToUse(),
                request == null ? null : request.getCashAmount());
        // No optimistic-lock catch here any more. Confirm holds the booking
        // row lock from its read to its commit, so a second confirm waits and
        // gets the CONFIRMED replay (200) instead of a zero-row UPDATE; the
        // old "Booking already confirmed by a concurrent request" 409 cannot
        // happen. If an optimistic failure ever does surface, the global
        // handler answers it as every other endpoint does (409 CONCURRENT_UPDATE).
        return ResponseEntity.ok(ApiResult.ok("Booking confirmed successfully",
                bookingService.confirmBooking(id, request)));
    }

    @PostMapping("/internal/events/{eventId}/change-notification")
    @Operation(summary = "Notify confirmed attendees of an event change/cancel (internal)",
            description = "Service-to-service only — event-service calls this after an organizer changes "
                    + "an event's time/venue or cancels it. Fans the notification out to the event's "
                    + "CONFIRMED attendees (SMS primary, WhatsApp fallback) asynchronously and returns 202. "
                    + "Authenticated with the shared X-Internal-Token; denied at the gateway edge.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "202",
                    description = "Broadcast accepted; attendees are notified asynchronously"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing or invalid X-Internal-Token")
    })
    public ResponseEntity<ApiResult<Void>> notifyEventChange(
            @PathVariable UUID eventId,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody(required = false) com.innbucks.bookingservice.dto.EventChangeNotificationRequest request
    ) {
        if (!authorizedInternal(internalToken)) {
            log.warn("Unauthorized POST /bookings/internal/events/{}/change-notification — bad X-Internal-Token",
                    eventId);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.<Void>builder()
                            .code("401 UNAUTHORIZED")
                            .message("Missing or invalid X-Internal-Token")
                            .data(null)
                            .build());
        }
        log.info("POST /bookings/internal/events/{}/change-notification changeType={}",
                eventId, request == null ? null : request.changeType());
        eventChangeNotificationService.broadcast(
                eventId,
                request == null ? null : request.changeType(),
                request == null ? null : request.eventTitle(),
                request == null ? null : request.newStartDateTime(),
                request == null ? null : request.newVenue(),
                request == null ? null : request.refundUntil(),
                request == null ? null : request.reason());
        return ResponseEntity.accepted()
                .body(ApiResult.<Void>builder()
                        .code("202 ACCEPTED")
                        .message("Event-change notification accepted")
                        .data(null)
                        .build());
    }

    /**
     * Constant-time shared-secret check for the internal confirm endpoint.
     * Mirrors loyalty-service's InternalMerchantLookupController and
     * event-service's consumeAvailability — {@code MessageDigest.isEqual}
     * so an attacker can't derive the token byte-by-byte from response-time
     * differences.
     */
    private boolean authorizedInternal(String presented) {
        if (expectedInternalToken == null || expectedInternalToken.isBlank()) {
            log.warn("innbucks.internal-api-token is not configured; rejecting internal call");
            return false;
        }
        if (presented == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expectedInternalToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}
