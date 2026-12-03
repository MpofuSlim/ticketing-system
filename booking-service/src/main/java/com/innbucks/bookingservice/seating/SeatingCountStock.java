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

import java.util.UUID;

/**
 * The stock of one count block (a standing area) on one event (TIC-6, V38).
 * Read-only to JPA: a sale and a release are guarded native statements
 * (TIC-40), so a stale entity can never write an old count back. The
 * database refuses {@code sold + held + blocked} above {@code capacity};
 * {@code blocked} is how many places are kept off sale (TIC-7).
 */
@Entity
@Immutable
@Table(name = "seating_count_stock")
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatingCountStock {

    @Id
    @Column(name = "block_id")
    private UUID blockId;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(nullable = false)
    private int capacity;

    @Column(nullable = false)
    private int sold;

    @Column(nullable = false)
    private int held;

    /** Places kept off sale (TIC-7): never sold, never held for a buyer. */
    @Column(nullable = false)
    private int blocked;

    @Column(name = "blocked_reason", length = 200)
    private String blockedReason;

    @Column(name = "blocked_by", length = 254)
    private String blockedBy;

    @Column(name = "blocked_at")
    private java.time.LocalDateTime blockedAt;

    /** What a buyer can still get here. */
    public int free() {
        return Math.max(0, capacity - sold - held - blocked);
    }
}
