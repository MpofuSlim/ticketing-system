-- V51: one organizer invoice per currency (TIC-180, selling tickets in ZWG).
--
-- A booking paid in ZWG carries ZWG amounts (V50), and commission on ZWG sales
-- is billed in ZWG (owner decision, 2026-12-16). So an invoice bills the sales
-- of ONE currency, named in event_invoices.currency (a column since V17), and
-- an organizer can have a USD and a ZWG invoice for the same period. The
-- idempotency key widens from (organizer, period) to (organizer, period,
-- currency).
--
-- Every invoice before this billed the cell's sales (USD on the ZW cell),
-- whatever its label said: its label came from the organizer's billing config,
-- which defaults to the cell currency. The label is upper-cased and trimmed
-- here so the per-currency lookups match it; no row can collide on the new key
-- (the old key was narrower). Check before the deploy that every row reads the
-- cell currency: SELECT currency, COUNT(*) FROM event_invoices GROUP BY 1;
--
-- event_invoices is small and written only by the nightly generator and admin
-- actions; fail fast rather than queue behind one.
SET LOCAL lock_timeout = '10s';

UPDATE event_invoices SET currency = UPPER(BTRIM(currency)) WHERE currency <> UPPER(BTRIM(currency));

ALTER TABLE event_invoices DROP CONSTRAINT uq_event_invoice_org_period;

ALTER TABLE event_invoices ADD CONSTRAINT uq_event_invoice_org_period_currency
    UNIQUE (organizer_uuid, period_start, period_end, currency);
