-- TIC-37: a seating plan is a DRAFT until its organizer (or InnBucks)
-- publishes it. Publishing is what the buyer side reads: the public map
-- (TIC-41) shows only a PUBLISHED plan and a seated booking (TIC-40) is
-- taken only on one. Every existing plan stays a draft (none is on sale:
-- seated booking isn't built yet). Constant default: no table rewrite.
ALTER TABLE seating_plans ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'DRAFT';
ALTER TABLE seating_plans ADD CONSTRAINT chk_seating_plans_status CHECK (status IN ('DRAFT', 'PUBLISHED'));
ALTER TABLE seating_plans ADD COLUMN published_at TIMESTAMP;
ALTER TABLE seating_plans ADD COLUMN published_by VARCHAR(254);
ALTER TABLE seating_plans ADD CONSTRAINT chk_seating_plans_published
    CHECK ((status = 'PUBLISHED') = (published_at IS NOT NULL));
