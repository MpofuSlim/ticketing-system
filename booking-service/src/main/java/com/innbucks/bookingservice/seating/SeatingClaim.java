package com.innbucks.bookingservice.seating;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One seat or unit taken on one event (TIC-6, V38): held for a booking being
 * paid, sold, or kept off sale by the organizer. A seat with no claim is
 * free. {@code uq_seating_claims_place (event_id, place_key)} refuses a second
 * claim on the same place, so a seat can never be sold twice, whoever asks.
 * A BLOCKED claim (kept off sale, TIC-7) carries why and who held it.
 */
@Entity
@Table(name = "seating_claims")
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatingClaim {

    public enum Status { HELD, SOLD, BLOCKED }

    @Id
    private UUID id;

    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;

    @Column(name = "place_key", nullable = false, updatable = false, length = 120)
    private String placeKey;

    @Column(name = "block_id", nullable = false, updatable = false)
    private UUID blockId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(name = "booking_id")
    private UUID bookingId;

    @Column(name = "booking_item_id")
    private UUID bookingItemId;

    @Column(name = "held_until")
    private LocalDateTime heldUntil;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    /** Why a BLOCKED seat is kept off sale (TIC-7); null on every other claim. */
    @Column(name = "hold_reason", length = 200)
    private String holdReason;

    /** Who kept it off sale (TIC-7): an organizer's id or a staff email. */
    @Column(name = "held_by", length = 254)
    private String heldBy;
}
