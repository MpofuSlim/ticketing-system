package com.innbucks.bookingservice.dto;

import com.innbucks.bookingservice.entity.Booking;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * Which page of an event's guest list. In the body and not in the URL because
 * what is searched for is a person's name, email or phone number, and URLs are
 * kept in logs and browser histories.
 */
@Schema(name = "GuestListRequest", description = "Every field is optional; no body at all is the first page.")
public record GuestListRequestDTO(

        @Schema(example = "0", defaultValue = "0", description = "Which page, from 0.")
        @Min(value = 0, message = "must be 0 or more")
        Integer page,

        @Schema(example = "50", defaultValue = "50", description = "Tickets on a page, at most 200.")
        @Min(value = 1, message = "must be between 1 and 200")
        @Max(value = 200, message = "must be between 1 and 200")
        Integer size,

        @Schema(example = "CONFIRMED", description = "Only tickets of bookings in this state: CONFIRMED is paid, "
                + "PENDING is held and not paid yet. Left out, every state.")
        Booking.BookingStatus status,

        @Schema(example = "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11", description = "Only this ticket type.")
        UUID categoryId,

        @Schema(example = "moyo", description = "Part of the buyer's or the guest's name or email, of the "
                + "confirmation number, or at least 4 digits of a phone number, typed any way (077 123 4567). Or a "
                + "whole ticket number or assigned number. Letter case doesn't matter.")
        @Size(max = 100, message = "must be at most 100 characters")
        String search) {
}
