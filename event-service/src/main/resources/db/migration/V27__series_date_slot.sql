-- TIC-125: a postponed series date keeps the slot it was made for.
--
-- A series date is made for one start of its schedule. Postponing it moves its
-- start, which would leave that start free, and the generator would then make
-- a second date there. series_slot_start holds the start the date was made for
-- (set the first time a series date is postponed, moved along when the series'
-- start times move), and the generator treats it as made.
ALTER TABLE events ADD COLUMN series_slot_start TIMESTAMP;

CREATE INDEX idx_events_series_slot ON events (series_id, series_slot_start)
    WHERE series_slot_start IS NOT NULL;
