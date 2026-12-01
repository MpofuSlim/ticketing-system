-- Review of seating layout versions (TIC-12).
--
-- V28 froze an APPROVED version. Review adds the rest, so the record of who
-- submitted, who decided and why can't be rewritten by any code path:
--   * a REJECTED version never changes and is never deleted either (it is the
--     record of a decision);
--   * only a DRAFT can be deleted;
--   * the status moves only DRAFT -> SUBMITTED (submit), SUBMITTED -> DRAFT
--     (withdraw), SUBMITTED -> APPROVED or REJECTED (the decision).
-- Inserts are unchecked, as before: a version is always inserted as a DRAFT by
-- the service, and a test may insert any state directly.
CREATE OR REPLACE FUNCTION seating_layout_versions_guard() RETURNS trigger AS $$
BEGIN
    IF OLD.status = 'APPROVED' THEN
        RAISE EXCEPTION 'An approved seating layout version can never change';
    END IF;
    IF OLD.status = 'REJECTED' THEN
        RAISE EXCEPTION 'A rejected seating layout version can never change';
    END IF;
    IF TG_OP = 'DELETE' THEN
        IF OLD.status <> 'DRAFT' THEN
            RAISE EXCEPTION 'Only a draft seating layout version can be deleted';
        END IF;
        RETURN OLD;
    END IF;
    IF NEW.layout_id <> OLD.layout_id OR NEW.number <> OLD.number THEN
        RAISE EXCEPTION 'A seating layout version never moves to another layout or number';
    END IF;
    IF OLD.status <> 'DRAFT' AND (NEW.content IS DISTINCT FROM OLD.content
            OR NEW.schema_version IS DISTINCT FROM OLD.schema_version
            OR NEW.image_key IS DISTINCT FROM OLD.image_key
            OR NEW.image_width IS DISTINCT FROM OLD.image_width
            OR NEW.image_height IS DISTINCT FROM OLD.image_height) THEN
        RAISE EXCEPTION 'Only a draft seating layout version can be edited';
    END IF;
    IF NEW.status <> OLD.status AND NOT (
            (OLD.status = 'DRAFT' AND NEW.status = 'SUBMITTED')
            OR (OLD.status = 'SUBMITTED' AND NEW.status IN ('DRAFT', 'APPROVED', 'REJECTED'))) THEN
        RAISE EXCEPTION 'A seating layout version can''t go from % to %', OLD.status, NEW.status;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- The staff review queue: submitted versions, oldest first.
CREATE INDEX idx_seating_layout_versions_submitted ON seating_layout_versions (submitted_at, version_id)
    WHERE status = 'SUBMITTED';
