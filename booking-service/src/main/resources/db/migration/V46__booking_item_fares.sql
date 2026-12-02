-- TIC-75: a ticket's fare. A ticket bought at a fare (CHILD, CONCESSION,
-- DISABILITY, INFANT, seat-service V13) records which one and its name as the
-- organizer wrote it, at the sale. NULL on every other ticket: the standard
-- fare.
--
-- takes_place: an infant on a lap is a ticket of its own (its own QR, free)
-- but takes no seat and no place in the category's stock, so every count of
-- places (stock, availability, agent caps, numbers) skips it. TRUE on every
-- existing ticket, which is what they all are.
-- A short lock: a busy booking table makes the migration fail and the old pod
-- serve on, rather than every booking request queue behind it.
SET LOCAL lock_timeout = '10s';

ALTER TABLE booking_items
    ADD COLUMN fare_type VARCHAR(20),
    ADD COLUMN fare_name VARCHAR(40),
    ADD COLUMN takes_place BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE booking_items ADD CONSTRAINT chk_booking_items_fare
    -- fare_type IS NOT NULL guards the last two branches: a branch that comes
    -- out NULL makes the whole CHECK NULL, which Postgres accepts.
    CHECK ((fare_type IS NULL AND fare_name IS NULL AND takes_place)
        OR (fare_type IS NOT NULL AND fare_type IN ('CHILD','CONCESSION','DISABILITY')
            AND fare_name IS NOT NULL AND takes_place)
        OR (fare_type IS NOT NULL AND fare_type = 'INFANT' AND fare_name IS NOT NULL AND NOT takes_place));
