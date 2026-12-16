-- TIC-186: a phone proved in the Super app (/auth/exchange) or at the gate
-- (/auth/gate/sign-in) is taken back from a business registration that was
-- never approved. The registration is kept, without the phone, and this
-- stamp tells the reviewer why its phone is gone.
-- Nullable, no default, no backfill: a catalogue-only change.
SET LOCAL lock_timeout = '10s';

ALTER TABLE users ADD COLUMN phone_released_at TIMESTAMP;
