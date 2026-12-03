-- TIC-53: for a high-demand event, InnBucks caps how many tickets one buyer
-- (one phone number; one email too when given) may hold or buy. NULL = no
-- limit, every event today. booking-service reads it live in the sales
-- window and counts under a lock. One nullable column: the previous image
-- ignores it.
ALTER TABLE events ADD COLUMN max_tickets_per_phone INTEGER;
ALTER TABLE events ADD CONSTRAINT chk_events_max_tickets_per_phone
    CHECK (max_tickets_per_phone IS NULL OR max_tickets_per_phone BETWEEN 1 AND 100);
