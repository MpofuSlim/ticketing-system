package com.innbucks.eventservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.LocalDateTime;

/**
 * A stored venue image (V32, TIC-2): its key and the size of its largest file.
 * Read-only here: rows are written and removed only by the native statements in
 * {@link com.innbucks.eventservice.repository.SeatingLayoutImageRepository}, and
 * the files' bytes are never mapped, so loading one never pulls an image into
 * memory.
 */
@Entity
@Immutable
@Table(name = "seating_layout_images")
@Getter
@NoArgsConstructor
public class SeatingLayoutImage {

    /** {@code <sha-256 of the upload>.jpg} or {@code .png}: see LayoutImages. */
    @Id
    @Column(name = "image_key", length = 80)
    private String imageKey;

    @Column(nullable = false)
    private int width;

    @Column(nullable = false)
    private int height;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "created_by", length = 255)
    private String createdBy;
}
