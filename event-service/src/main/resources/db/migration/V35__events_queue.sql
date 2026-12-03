-- TIC-52: a high-demand event's on-sale queue. When set, buyers join a queue
-- in booking-service and need an admission pass to book; the queue opens
-- when ticket sales open (sales_start_at), and booking-service admits this
-- many people a minute. NULL = no queue, every event today. One nullable
-- column: the previous image ignores it.
ALTER TABLE events ADD COLUMN queue_admit_per_minute INTEGER;
ALTER TABLE events ADD CONSTRAINT chk_events_queue_admit_per_minute
    CHECK (queue_admit_per_minute IS NULL OR queue_admit_per_minute BETWEEN 1 AND 100000);
