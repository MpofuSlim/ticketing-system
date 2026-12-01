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
 * database refuses {@code sold + held} above {@code capacity}.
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
}
