package com.innbucks.seatservice.entity;

import jakarta.persistence.*;
import lombok.*;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * A fare type on a ticket type (V13, TIC-75): Child, Concession, Disability
 * or Infant on a lap, sold on the ticket type's own stock. A paid fare is a
 * FIXED amount (charged as the lower of it and the ticket's price after its
 * tier) or a PERCENT of that price; an infant on a lap is always free and
 * takes no place. booking-service keeps each ticket's fare name and price as
 * sold, so nothing here restates a sale.
 *
 * <p>{@link #categoryId} is a plain column, like the add-ons', so nothing
 * here can lazy-load a category.
 */
@Entity
@Table(name = "seat_category_fares")
@EntityListeners(AuditingEntityListener.class)
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SeatCategoryFare {

    /** The fare types a ticket type may offer, each at most once. */
    public enum FareType {
        CHILD("Child"),
        CONCESSION("Concession"),
        DISABILITY("Passenger with a disability"),
        INFANT("Infant on a lap");

        private final String defaultName;

        FareType(String defaultName) {
            this.defaultName = defaultName;
        }

        public String defaultName() {
            return defaultName;
        }
    }

    /** How a paid fare is priced; null for an infant, who is free. */
    public enum PriceMode { FIXED, PERCENT }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "category_id", nullable = false, updatable = false)
    private UUID categoryId;

    /** 0-based display order. */
    @Column(nullable = false)
    private int position;

    @Enumerated(EnumType.STRING)
    @Column(name = "fare_type", nullable = false, length = 20)
    private FareType fareType;

    /** What the buyer and the ticket read, e.g. "Child" or "Pensioner". */
    @Column(nullable = false, length = 40)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "price_mode", length = 10)
    private PriceMode priceMode;

    /** FIXED only: the fare's price, above 0. */
    @Column(precision = 10, scale = 2)
    private BigDecimal amount;

    /** PERCENT only: 1 to 99, of the ticket's price after its tier. */
    private Integer percent;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @CreatedBy
    @Column(name = "created_by", updatable = false, length = 255)
    private String createdBy;

    @LastModifiedBy
    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    @PrePersist
    public void onCreate() {
        this.createdAt = LocalDateTime.now(ZoneOffset.UTC);
    }

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }
}
