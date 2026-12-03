-- Venue images for seating layouts (TIC-2), kept in Postgres (owner decision,
-- 2026-12-03: no S3 access; event banners already live here).
--
-- An image is stored once per content: its key is the SHA-256 of the bytes
-- uploaded plus the extension of what we serve ("<64 hex>.jpg" / ".png"), so
-- the same upload on two layouts is one row. Each image has one file per width
-- it is served at (1024 and 2048 pixels wide, never upscaled), re-encoded from
-- the upload. seating_layout_versions.image_key (V28) names the image; the
-- foreign key below keeps a version from naming one that is gone. The V28
-- trigger already freezes the image of a version that is not a DRAFT.
SET LOCAL lock_timeout = '10s';

CREATE TABLE seating_layout_images (
    image_key   VARCHAR(80)  PRIMARY KEY,
    -- The largest file's size in pixels: what a version's image_width/height hold.
    width       INTEGER      NOT NULL,
    height      INTEGER      NOT NULL,
    created_at  TIMESTAMP    NOT NULL,
    created_by  VARCHAR(255),
    CONSTRAINT chk_seating_layout_images_key CHECK (image_key ~ '^[0-9a-f]{64}\.(jpg|png)$'),
    CONSTRAINT chk_seating_layout_images_size CHECK (width > 0 AND height > 0)
);

CREATE TABLE seating_layout_image_files (
    image_key     VARCHAR(80)  NOT NULL REFERENCES seating_layout_images (image_key) ON DELETE CASCADE,
    width         INTEGER      NOT NULL,
    height        INTEGER      NOT NULL,
    data          BYTEA        NOT NULL,
    PRIMARY KEY (image_key, width),
    CONSTRAINT chk_seating_layout_image_files_size CHECK (width > 0 AND height > 0)
);

-- Every image_key a version holds today is NULL (nothing could set one before
-- TIC-2), so the constraint validates at once.
ALTER TABLE seating_layout_versions
    ADD CONSTRAINT fk_seating_layout_versions_image
        FOREIGN KEY (image_key) REFERENCES seating_layout_images (image_key);

CREATE INDEX idx_seating_layout_versions_image ON seating_layout_versions (image_key)
    WHERE image_key IS NOT NULL;
