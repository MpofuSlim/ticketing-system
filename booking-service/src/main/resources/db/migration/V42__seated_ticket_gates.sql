-- TIC-43: a seated ticket says which gates serve its section.
--
--   seating_gates  JSON array of {code, name}, the gates the approved map
--                  lists for the ticket's section when it was sold. NULL when
--                  the map names none, and on every category ticket.
--
-- Copied at the sale, like seating_section: the ticket keeps saying what it
-- said when it was sold, and the gate check at scan (TIC-44) needs no map read.
--
-- Additive: one nullable column, no default, no rewrite. The previous image
-- ignores it.
SET LOCAL lock_timeout = '10s';

ALTER TABLE booking_items ADD COLUMN seating_gates TEXT;

ALTER TABLE booking_items ADD CONSTRAINT chk_booking_items_seating_gates
    CHECK (seating_gates IS NULL OR seating_block_id IS NOT NULL);
