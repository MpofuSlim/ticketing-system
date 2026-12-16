-- TIC-184: the InnBucks code and EcoCash pollers check the least recently
-- checked open payments first.
--
-- They used to read the first 100 open payments in no order. With more than
-- 100 open (a flood of unpaid codes or prompts), the same rows were asked
-- every 20 s and a customer who paid outside them never got tickets.
--
--   poll_checked_at   when a poller last asked the rail about this payment.
--                     Stamped BEFORE the rail is asked, so a payment whose
--                     check keeps failing moves to the back of the order
--                     instead of holding the head. NULL = never asked; the
--                     poller orders by COALESCE(poll_checked_at, created_at).
--
-- Nullable with no default: a catalogue change, no rewrite, and the previous
-- image ignores it. The partial index covers only open code and EcoCash rows
-- and must stay identical in shape to PaymentRepository.findPollDue's order.
SET LOCAL lock_timeout = '10s';

ALTER TABLE payment ADD COLUMN poll_checked_at TIMESTAMP WITH TIME ZONE;

CREATE INDEX idx_payment_poll_due
    ON payment (payment_rail, (COALESCE(poll_checked_at, created_at)))
    WHERE status = 'TOKEN_ISSUED' AND payment_rail IN ('INNBUCKS_CODE', 'ECOCASH');
