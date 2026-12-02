-- TIC-141: an event draws its own features on its seating plan (this show's
-- stage, screens, a bar in the field), and a count block on a standing
-- section may name a zone and draw its outline inside the section ("Golden
-- Circle"). Display only: nothing that sells, counts or prices reads them.
-- Nullable columns with no default: no rewrite; the tables are small.
SET LOCAL lock_timeout = '10s';
ALTER TABLE seating_plans ADD COLUMN features TEXT;
ALTER TABLE seating_plan_blocks ADD COLUMN zone_name VARCHAR(100);
ALTER TABLE seating_plan_blocks ADD COLUMN zone_shape TEXT;
