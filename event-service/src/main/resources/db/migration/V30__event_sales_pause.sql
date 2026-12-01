-- TIC-37: an organizer (or InnBucks) pauses ticket sales for one event and
-- resumes them later. While sales_paused_at is set the event reads
-- SALES_PAUSED (SalesStatus.of): still listed, every ticket still valid,
-- no new booking on any channel; a hold made before the pause can still be
-- paid. A series pause (series_paused_at, V25) reads the same way.
-- Three nullable columns: the previous image ignores them.
ALTER TABLE events ADD COLUMN sales_paused_at TIMESTAMP;
ALTER TABLE events ADD COLUMN sales_pause_reason VARCHAR(500);
ALTER TABLE events ADD COLUMN sales_paused_by VARCHAR(254);
