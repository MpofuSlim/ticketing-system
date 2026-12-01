-- Allow the WRONG_GATE scan outcome (TIC-44).
--
-- A scanner may name the gate it stands at. A seated ticket whose section that
-- gate doesn't serve (the gates copied onto the ticket at the sale, V42) is
-- refused WITHOUT redeeming it, and the refusal is audited like every other
-- outcome. Rewritten, as V23 and V30 did, because the CHECK is what keeps an
-- outcome no report groups by out of the table.
SET LOCAL lock_timeout = '10s';

ALTER TABLE scan_attempts DROP CONSTRAINT IF EXISTS chk_outcome;

ALTER TABLE scan_attempts ADD CONSTRAINT chk_outcome CHECK (outcome IN (
    'ALLOWED','ALREADY_REDEEMED','WRONG_ORGANIZER',
    'NOT_ASSIGNED_TO_EVENT','TICKET_NOT_FOUND','BOOKING_NOT_CONFIRMED',
    'WRONG_EVENT_DAY','WRONG_EVENT','WRONG_GATE'
));
