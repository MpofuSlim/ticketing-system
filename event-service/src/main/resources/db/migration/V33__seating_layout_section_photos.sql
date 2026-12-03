-- A photo of the view from a section (TIC-145), for buyer apps' "your view".
--
-- Kept beside the map, not inside it: a photo written into a version's content
-- would have to be sent back untouched by every map save, and one stale save
-- would wipe it. One photo per section of a version, named by the section's
-- code as the map spells it. The photo itself is an ordinary layout image
-- (V32): stored once per content, re-encoded, served by its hash.
SET LOCAL lock_timeout = '10s';

CREATE TABLE seating_layout_section_photos (
    version_id    UUID         NOT NULL REFERENCES seating_layout_versions (version_id) ON DELETE CASCADE,
    section_code  VARCHAR(16)  NOT NULL,
    image_key     VARCHAR(80)  NOT NULL REFERENCES seating_layout_images (image_key),
    width         INTEGER      NOT NULL,
    height        INTEGER      NOT NULL,
    created_at    TIMESTAMP    NOT NULL,
    created_by    VARCHAR(255),
    PRIMARY KEY (version_id, section_code),
    CONSTRAINT chk_seating_layout_section_photos_size CHECK (width > 0 AND height > 0)
);

CREATE INDEX idx_seating_layout_section_photos_image ON seating_layout_section_photos (image_key);

-- A photo changes only while its version is a DRAFT, whoever asks: once
-- submitted, what InnBucks reviews and what buyers see stays fixed, like the
-- map (V28/V29). A row whose version is gone is being removed with it (a
-- draft's delete, ON DELETE CASCADE), which only a DRAFT allows.
CREATE FUNCTION seating_layout_section_photos_guard() RETURNS trigger AS $$
DECLARE
    v_status VARCHAR(20);
BEGIN
    SELECT status INTO v_status FROM seating_layout_versions
     WHERE version_id = CASE WHEN TG_OP = 'DELETE' THEN OLD.version_id ELSE NEW.version_id END;
    IF TG_OP = 'UPDATE' AND NEW.version_id <> OLD.version_id THEN
        RAISE EXCEPTION 'A section photo never moves to another version';
    END IF;
    IF v_status IS NOT NULL AND v_status <> 'DRAFT' THEN
        RAISE EXCEPTION 'Only a DRAFT version''s section photos can change (status %)', v_status;
    END IF;
    RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_seating_layout_section_photos_guard
    BEFORE INSERT OR UPDATE OR DELETE ON seating_layout_section_photos
    FOR EACH ROW EXECUTE FUNCTION seating_layout_section_photos_guard();
