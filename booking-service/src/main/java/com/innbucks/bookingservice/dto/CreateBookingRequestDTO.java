package com.innbucks.bookingservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.util.List;
import java.util.UUID;

@Data
@Schema(name = "CreateBookingRequest")
public class CreateBookingRequestDTO {

    @Schema(example = "dc74382d-26ab-431d-b049-1c3a6d8dba51",
            description = "UUID of the event being booked.")
    @NotNull(message = "Event ID is required")
    private UUID eventId;

    // The purchaser's full name. Required for guest bookings. For an
    // authenticated customer the JWT's firstName/lastName is the FALLBACK
    // when this is absent — a value sent here always wins, so a customer
    // booking under a different display name than their profile can. The
    // controller resolves the final value and writes it back onto this
    // field before the service reads it.
    @Schema(example = "Alice Moyo", nullable = true,
            description = "The purchaser's full name. Required for guest (unauthenticated) bookings; for an "
                    + "authenticated customer it defaults to the name on their profile when omitted. "
                    + "Shown to the organizer as who bought the tickets.")
    @Size(max = 120, message = "Full name must be at most 120 characters")
    private String customerName;

    // Optional. Guest web bookings (no JWT) send userEmail and phoneNumber
    // here so the booking can be looked up later. When the request is
    // authenticated, the JWT's email/phone claims win and these fields are
    // ignored.
    @Schema(example = "alice@example.com", nullable = true,
            description = "Only required for guest (unauthenticated) bookings. Ignored when a JWT is present. "
                    + "At most 255 characters.")
    @Size(max = 255, message = "Email must be at most 255 characters")
    private String userEmail;

    @Schema(example = "+263771234567", nullable = true,
            description = "Only required for guest (unauthenticated) bookings. Ignored when a JWT is present.")
    private String phoneNumber;

    @Schema(example = "EARLY10", nullable = true,
            description = "Optional promo code for this event, any letter case. Its discount comes off each "
                    + "eligible ticket's price (after any price tier). An invalid, expired or used-up code "
                    + "refuses the booking (data.errorCode PROMO_CODE_*): the buyer removes it or fixes it.")
    @Size(max = 40, message = "Promo code must be at most 40 characters")
    private String promoCode;

    @Schema(example = "2", nullable = true,
            description = "The event's termsVersion the buyer read and accepted. Required when the event has "
                    + "terms (TERMS_NOT_ACCEPTED otherwise); a version that is no longer current is "
                    + "TERMS_CHANGED. Leave it out when the event has none.")
    private Integer acceptedTermsVersion;

    @Schema(example = "ZWG", nullable = true, allowableValues = {"USD", "ZWG"},
            description = "Optional. The currency to pay in, any letter case: USD (the default) or ZWG. ZWG only "
                    + "on an event that sells in ZWG (its zwgPricing is set, see GET /bookings/currencies/{eventId}); "
                    + "otherwise 409 CURRENCY_NOT_OFFERED. Every amount on the booking is then in this currency, "
                    + "fixed when the tickets are held.")
    @Pattern(regexp = "(?i)\\s*(USD|ZWG)\\s*", message = "Must be USD or ZWG.")
    private String currency;

    @Schema(description = "One entry per ticket to book, in the order the tickets should be issued. "
            + "Each may name the attendee who will hold that ticket.")
    @NotEmpty(message = "At least one seat is required")
    private List<@Valid SeatItemRequest> seats;

    // Each entry requests one ticket in the given category. GA model: the
    // service claims capacity per category; the ticket itself is fungible.
    @Data
    @Schema(name = "SeatItemRequest",
            description = "Requests one ticket in the given category, optionally naming who will hold it.")
    public static class SeatItemRequest {

        @Schema(example = "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                description = "UUID of the seat category (VIP, GA, etc.).")
        @NotNull(message = "Category ID is required")
        private UUID categoryId;

        // Optional. Omit for the purchaser's own ticket. When present, this
        // ticket is issued in the attendee's name; with a phone, its QR is
        // delivered to the ATTENDEE instead of the purchaser (falling back to
        // the purchaser only if that send fails).
        @Schema(nullable = true,
                description = "Optional attendee for THIS ticket. Omit for the purchaser's own ticket. When "
                        + "present, the ticket is issued in the attendee's name; with a `phoneNumber`, its "
                        + "WhatsApp QR goes to the attendee INSTEAD of the purchaser (purchaser fallback only "
                        + "if that send fails); an `email` additionally gets a one-ticket confirmation.")
        @Valid
        private AttendeeRequest attendee;

        @Schema(nullable = true,
                description = "This ticket's answers to the event's booking questions: the ones whose "
                        + "categoryIds is empty or names this ticket's category. Leave out an optional "
                        + "question that was skipped. Checked at booking (ANSWERS_INVALID).")
        @Size(max = 20, message = "At most 20 answers per ticket")
        private List<@Valid AnswerRequest> answers;

        @Schema(nullable = true, example = "[\"a1b2c3d4-0e1f-4a2b-8c3d-4e5f6a7b8c01\"]",
                description = "Add-ons for THIS ticket: ids from its category's addOns, each at most once. "
                        + "Checked at booking (ADD_ONS_INVALID); a limit reached is ADD_ON_SOLD_OUT.")
        @Size(max = 10, message = "At most 10 add-ons per ticket")
        private List<UUID> addOnIds;

        @Schema(nullable = true, example = "N1",
                description = "Only for an event sold on a seating plan: the map section to sit in, e.g. "
                        + "\"N1\". Left out, the best place for this ticket type is chosen anywhere on the plan. "
                        + "Either way a booking's tickets of one type and section are kept together where they "
                        + "can be. Refused on an event with no seating plan (400 SECTION_NOT_ON_SALE).")
        @Size(max = 40, message = "sectionCode is at most 40 characters")
        private String sectionCode;

        @Schema(nullable = true, example = "N1:A:12",
                description = "Only for an event sold on a seating plan: the seat (section:row:seat) or unit "
                        + "(section:unit) this ticket is for, as the map names it, in any letter case. Left out, "
                        + "the best place is chosen. A seat this ticket type doesn't sell, or the same seat twice, "
                        + "is 400 SEAT_NOT_ON_SALE; a seat someone else took first is 409 SEAT_TAKEN with up to "
                        + "five free seats nearby. With a sectionCode, the seat must be in that section.")
        @Size(max = 120, message = "seatKey is at most 120 characters")
        private String seatKey;

        @Schema(nullable = true, example = "CHILD",
                description = "Optional fare for THIS ticket: CHILD, CONCESSION, DISABILITY or INFANT, one its "
                        + "category's `fares` offers. Left out = the standard fare. A fare is priced from the "
                        + "price after any price tier, then a promo code applies. INFANT is an infant on a lap: "
                        + "free, takes no seat or place, at most one per other ticket in the booking, and has no "
                        + "add-ons, sectionCode or seatKey. Refused before anything is held: 400 FARES_INVALID "
                        + "(data.fares, by seats[i].fareType) or 400 INFANT_NEEDS_ADULT.")
        @Size(max = 20, message = "fareType is at most 20 characters")
        private String fareType;
    }

    @Data
    @Schema(name = "AnswerRequest", description = "One answer to a booking question.")
    public static class AnswerRequest {

        @Schema(example = "7b1e2c4a-0d3f-4e5a-9b6c-1a2b3c4d5e01")
        @NotNull(message = "questionId is required")
        private UUID questionId;

        @Schema(example = "M", description = "Always a string. CHECKBOX: \"true\" or \"false\"; DATE: yyyy-MM-dd; "
                + "CHOICE: one of the options as written.")
        @Size(max = 2000, message = "Answer must be at most 2000 characters")
        private String value;
    }

    @Data
    @Schema(name = "AttendeeRequest",
            description = "Who will hold one ticket. `fullName` is required once the object is present; "
                    + "`phoneNumber` and `email` are optional but at least one is needed for the ticket to be "
                    + "delivered to the attendee directly.")
    public static class AttendeeRequest {

        @Schema(example = "Tendai Ncube", description = "The attendee's full name — printed on the ticket "
                + "and shown to the organizer and gate staff.")
        @NotBlank(message = "Attendee full name is required")
        @Size(max = 120, message = "Attendee full name must be at most 120 characters")
        private String fullName;

        @Schema(example = "tendai@example.com", nullable = true,
                description = "Optional. If given, the attendee receives a confirmation email for their ticket.")
        @Email(message = "Attendee email is not a valid email address")
        @Size(max = 255, message = "Attendee email must be at most 255 characters")
        private String email;

        // Validated + canonicalised to E.164 by the controller (same
        // MsisdnValidator path as the purchaser's phone). Stored normalised.
        @Schema(example = "+263772000000", nullable = true,
                description = "Optional. If given, the attendee receives their ticket's QR over WhatsApp. "
                        + "Validated like the purchaser's number: full international format, or a local "
                        + "number for this deployment's country.")
        @Size(max = 32, message = "Attendee phone number must be at most 32 characters")
        private String phoneNumber;
    }
}
