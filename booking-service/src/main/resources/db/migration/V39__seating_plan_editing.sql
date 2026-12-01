-- Editing seating plans (TIC-36).
--
-- sell_mode: how a block sells. BY_SEAT names a place on every ticket (a seat,
--   or a unit sold whole); BY_COUNT sells a number of places with none named (a
--   standing area, or unreserved seating in a stand). A count block keeps its
--   capacity, every other block none. V38 blocks are backfilled from that rule.
-- own_edits: a series date's plan someone has changed since it was copied from
--   the template. "Apply to dates" leaves those alone.
-- The (plan_id, position) key is checked at commit, so blocks can swap places
--   within one save.
--
-- Additive (two columns with defaults and a deferrable key); the previous
-- image ignores the columns. No table is rewritten: both columns have a
-- constant default.
SET LOCAL lock_timeout = '10s';

ALTER TABLE seating_plan_blocks ADD COLUMN sell_mode VARCHAR(16) NOT NULL DEFAULT 'BY_SEAT';
UPDATE seating_plan_blocks SET sell_mode = 'BY_COUNT' WHERE capacity IS NOT NULL;
ALTER TABLE seating_plan_blocks ADD CONSTRAINT chk_seating_plan_blocks_sell_mode
    CHECK (sell_mode IN ('BY_SEAT', 'BY_COUNT'));
ALTER TABLE seating_plan_blocks ADD CONSTRAINT chk_seating_plan_blocks_count_capacity
    CHECK ((sell_mode = 'BY_COUNT') = (capacity IS NOT NULL));

ALTER TABLE seating_plan_blocks DROP CONSTRAINT uq_seating_plan_blocks_position;
ALTER TABLE seating_plan_blocks ADD CONSTRAINT uq_seating_plan_blocks_position
    UNIQUE (plan_id, position) DEFERRABLE INITIALLY DEFERRED;

ALTER TABLE seating_plans ADD COLUMN own_edits BOOLEAN NOT NULL DEFAULT FALSE;
