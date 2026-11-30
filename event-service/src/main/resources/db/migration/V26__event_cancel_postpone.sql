-- V26: cancelling and postponing an event (TIC-58).
--
-- Cancel: the event stops selling for good and its bookings are cancelled
-- and refunded (booking-service V37 does the bookings). The row stays: buyers
-- still open the event from their tickets and see that it was cancelled.
--
--   cancelled_at         when it was cancelled (UTC); NULL = not cancelled.
--   cancellation_reason  what the organizer told the buyers.
--   cancelled_by         who cancelled it (the token's name: an email for staff).
--
-- A cancelled event is never live again: chk_events_cancelled_inactive.
--
-- Postpone: the event moves to a new time IN PLACE (same event, same tickets,
-- same QR codes) and keeps selling. Buyers who bought before it may ask for
-- their money back until refund_window_until.
--
--   postponed_at              the latest postponement (UTC); NULL = never postponed.
--   original_start_date_time  the start before the FIRST postponement, kept for
--   original_end_date_time    the record; later postponements leave them alone.
--   postponement_reason       what the organizer told the buyers.
--   refund_window_until       the last moment a buyer may ask for a refund (UTC);
--                             NULL = the organizer offered none.
--
-- Additive: nullable columns, NULL on every existing row; an older image that
-- never reads them is unaffected. The CHECK holds on every existing row.

SET LOCAL lock_timeout = '10s';

ALTER TABLE events ADD COLUMN cancelled_at TIMESTAMP;
ALTER TABLE events ADD COLUMN cancellation_reason VARCHAR(1000);
ALTER TABLE events ADD COLUMN cancelled_by VARCHAR(254);
ALTER TABLE events ADD COLUMN postponed_at TIMESTAMP;
ALTER TABLE events ADD COLUMN original_start_date_time TIMESTAMP;
ALTER TABLE events ADD COLUMN original_end_date_time TIMESTAMP;
ALTER TABLE events ADD COLUMN postponement_reason VARCHAR(1000);
ALTER TABLE events ADD COLUMN refund_window_until TIMESTAMP;

ALTER TABLE events ADD CONSTRAINT chk_events_cancelled_inactive
    CHECK (cancelled_at IS NULL OR active = false) NOT VALID;
ALTER TABLE events VALIDATE CONSTRAINT chk_events_cancelled_inactive;

-- booking-service asks for the events cancelled since a moment it already
-- knows (GET /events/internal/cancellations), so it never misses one.
CREATE INDEX idx_events_cancelled_at ON events (cancelled_at) WHERE cancelled_at IS NOT NULL;
