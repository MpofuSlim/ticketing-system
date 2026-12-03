package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.SeatingLayoutImage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Venue images and their files (V32, TIC-2). Native statements throughout: the
 * files' bytes are not mapped, and both inserts are {@code ON CONFLICT DO
 * NOTHING}, so two uploads of the same image at once store it once.
 */
public interface SeatingLayoutImageRepository extends JpaRepository<SeatingLayoutImage, String> {

    @Query("SELECT i.imageKey FROM SeatingLayoutImage i WHERE i.imageKey IN :keys")
    List<String> findExistingKeys(@Param("keys") Collection<String> keys);

    @Modifying
    @Query(value = """
            INSERT INTO seating_layout_images (image_key, width, height, created_at, created_by)
            VALUES (:key, :width, :height, :at, :by)
            ON CONFLICT (image_key) DO NOTHING""", nativeQuery = true)
    int insertImage(@Param("key") String key, @Param("width") int width, @Param("height") int height,
                    @Param("at") LocalDateTime at, @Param("by") String by);

    @Modifying
    @Query(value = """
            INSERT INTO seating_layout_image_files (image_key, width, height, data)
            VALUES (:key, :width, :height, :data)
            ON CONFLICT (image_key, width) DO NOTHING""", nativeQuery = true)
    int insertFile(@Param("key") String key, @Param("width") int width, @Param("height") int height,
                   @Param("data") byte[] data);

    @Query(value = "SELECT data FROM seating_layout_image_files WHERE image_key = :key AND width = :width",
            nativeQuery = true)
    Optional<byte[]> findFile(@Param("key") String key, @Param("width") int width);

    /**
     * Removes an image no version names any more (its files go with it, ON
     * DELETE CASCADE). A version that names it keeps it: the foreign key and the
     * NOT EXISTS both say so. Its own transaction, so it can run after the
     * change that let the image go has committed.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Modifying
    @Query(value = """
            DELETE FROM seating_layout_images i
             WHERE i.image_key = :key
               AND NOT EXISTS (SELECT 1 FROM seating_layout_versions v WHERE v.image_key = :key)""",
            nativeQuery = true)
    int deleteIfUnused(@Param("key") String key);
}
