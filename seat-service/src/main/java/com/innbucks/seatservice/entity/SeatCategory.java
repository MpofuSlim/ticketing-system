package com.innbucks.seatservice.entity;

import jakarta.persistence.*;
import lombok.*;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "seat_categories")
@EntityListeners(AuditingEntityListener.class)
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SeatCategory {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private UUID eventId;

    @Column(nullable = false)
    private String name;

    private String description;

    /**
     * The full ticket price, charged once every price tier has closed
     * ({@link SeatCategoryPriceTier}). A tier never changes it.
     */
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal price;

    /**
     * The ticket type's own ZWG price (V14, TIC-180), used only when the event
     * sells in ZWG at the organizer's own prices. NULL = none.
     */
    @Column(name = "zwg_price", precision = 10, scale = 2)
    private BigDecimal zwgPrice;

    @Column(nullable = false)
    private Integer totalSeats;

    @Column(nullable = false)
    private Integer availableSeats;

    @Column(nullable = false)
    private boolean deleted = false;

    // LAZY (the @OneToMany default) and never walked: a category can hold up
    // to 500,000 seats. Section counts come from SeatRepository.countSections.
    // Excluded from Lombok's equals/hashCode/toString for the same reason as
    // Seat.category.
    @OneToMany(mappedBy = "category", cascade = CascadeType.ALL)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private List<Seat> seats;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** Actor (organizer uuid, or JWT email fallback) that created this row,
     *  auto-stamped by JPA auditing. See JpaAuditingConfig. */
    @CreatedBy
    @Column(name = "created_by", updatable = false, length = 255)
    private String createdBy;

    /** Actor that last updated this row (JPA auditing; equals createdBy on INSERT). */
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
