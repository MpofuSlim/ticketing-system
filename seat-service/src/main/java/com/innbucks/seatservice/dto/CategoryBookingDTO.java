package com.innbucks.seatservice.dto;

import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

// Mirror of booking-service's CategoryBookingDTO: one ticket of the page that
// GET /bookings/by-event/{id}/ticket-types returns per ticket type, passed on
// in the analytics response.
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CategoryBookingDTO {

    public enum BookingStatus { PENDING, CONFIRMED, CANCELLED }

    private UUID bookingId;
    private String userEmail;
    private UUID eventId;
    private BookingStatus status;
    private String confirmationNumber;
    private UUID seatId;
    private UUID categoryId;
    private String categoryName;
    private String rowLabel;
    private Integer seatNumber;
    private String ticketNumber;
    private BigDecimal priceAtBooking;
    private LocalDateTime bookedAt;
    private LocalDateTime updatedAt;
    // For PENDING bookings: the instant the seat hold lapses. Null for
    // CONFIRMED (paid) and CANCELLED bookings.
    private LocalDateTime expiresAt;
    // The currency of priceAtBooking (TIC-180): the booking's, USD or ZWG.
    // Null from a booking-service older than V50: the cell's.
    private String currency;
}
