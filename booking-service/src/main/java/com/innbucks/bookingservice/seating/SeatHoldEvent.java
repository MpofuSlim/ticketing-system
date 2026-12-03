package com.innbucks.bookingservice.seating;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One seat kept off sale or put back on sale, or a count block's number of
 * kept-off-sale places set (TIC-7, V49). For a count block, {@code placeKey}
 * is the section code. Append-only: the
 * entity is immutable, the repository only saves and reads, and a trigger
 * refuses UPDATE and DELETE.
 */
@Entity
@Immutable
@Table(name = "seating_hold_events")
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatHoldEvent {

    public enum Action { HOLD, RELEASE, SET }

    @Id
    private UUID id;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "place_key", nullable = false, length = 120)
    private String placeKey;

    @Column(name = "block_id", nullable = false)
    private UUID blockId;

    @Column(nullable = false, length = 8)
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    private Action action;

    /** SET on a count block: how many of its places are now kept off sale. */
    private Integer places;

    @Column(length = 200)
    private String reason;

    @Column(nullable = false, length = 254)
    private String actor;

    @Column(nullable = false)
    private LocalDateTime at;
}
