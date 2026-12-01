-- TIC-40: a booking on a PUBLISHED seating plan puts each ticket on the plan.
--
--   seating_block_id  the plan block the ticket was sold from (its stock);
--   seating_section   the map section's code, for every seated ticket;
--   seat_key          the seat or unit the ticket holds (N1:A:12, VIP:T4);
--                     NULL for a ticket sold by count (standing, or a seated
--                     section sold unreserved), whose place is not named.
--
-- All NULL on every existing row and on every ticket of an event without a
-- plan: those tickets are category tickets, exactly as before. The seat's
-- claim (seating_claims) is the stock; these columns are what the ticket
-- says, and what a release or a resurrect reads.
--
-- Additive: nullable columns, no default, no rewrite. The previous image
-- ignores them.
SET LOCAL lock_timeout = '10s';

ALTER TABLE booking_items ADD COLUMN seating_block_id UUID;
ALTER TABLE booking_items ADD COLUMN seating_section VARCHAR(40);
ALTER TABLE booking_items ADD COLUMN seat_key VARCHAR(120);

ALTER TABLE booking_items ADD CONSTRAINT chk_booking_items_seating
    CHECK ((seating_block_id IS NULL) = (seating_section IS NULL)
       AND (seat_key IS NULL OR seating_block_id IS NOT NULL));
