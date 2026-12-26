package com.innbucks.seatservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.util.UUID;

/**
 * One section of a ticket type (V15): its label, how many seats it has and an
 * optional image. Written with the ticket type and never changed. A seat has
 * no row of its own: tickets are sold by count, or from booking-service's
 * seating plan.
 *
 * <p>{@link #categoryId} is a plain column, like the price tiers', so nothing
 * here can lazy-load a category.
 */
@Entity
@Immutable
@Table(name = "seat_category_sections")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SeatCategorySection {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "category_id", nullable = false)
    private UUID categoryId;

    /** 0-based, in the order the organizer listed them. */
    @Column(nullable = false)
    private int position;

    @Column(nullable = false)
    private String label;

    @Column(name = "seat_count", nullable = false)
    private int seatCount;

    @Column(name = "image_url", length = 1024)
    private String imageUrl;
}
