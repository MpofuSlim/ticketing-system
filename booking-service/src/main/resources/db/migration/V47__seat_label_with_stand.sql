-- TIC-139: a venue ticket's printed place can carry the section's stand and
-- tier in front ("East Stand, Upper, Section N1, Row A, Seat 12"). Each is up
-- to 100 characters, so the label is widened. Raising a VARCHAR limit changes
-- only the catalogue in Postgres: no rewrite, no long lock.
SET LOCAL lock_timeout = '10s';
ALTER TABLE booking_items ALTER COLUMN seat_label TYPE VARCHAR(400);
