package com.innbucks.bookingservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** One ticket type of an event: its tickets counted and added up, and a page of them. */
@Schema(name = "TicketTypeBookings")
public record TicketTypeBookingsDTO(

        @Schema(example = "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11")
        UUID categoryId,

        @Schema(example = "120", description = "Tickets ever booked: pending, paid and cancelled together.")
        long tickets,

        @Schema(example = "4", description = "Held and not paid yet.")
        long pendingTickets,

        @Schema(example = "100")
        long paidTickets,

        @Schema(example = "16", description = "Lapsed, cancelled or refunded.")
        long cancelledTickets,

        @Schema(example = "4", description = "The pending tickets that take a place: an infant on a lap takes none.")
        long pendingPlaces,

        @Schema(example = "98", description = "The paid tickets that take a place.")
        long paidPlaces,

        @Schema(description = "When the newest of them was booked.")
        LocalDateTime lastBookedAt,

        @Schema(description = "What the pending and the paid tickets cost, per currency, the cell's first. Never "
                + "added across currencies. A currency with cancelled tickets only is left out.")
        List<Revenue> revenue,

        @Schema(description = "This page of the ticket type's tickets, newest booking first.")
        List<CategoryBookingDTO> items) {

    @Schema(name = "TicketTypeRevenue")
    public record Revenue(
            @Schema(example = "USD") String currency,
            @Schema(example = "4") long pendingTickets,
            @Schema(example = "100") long paidTickets,
            @Schema(example = "240.00") BigDecimal pending,
            @Schema(example = "6000.00") BigDecimal paid) {
    }
}
