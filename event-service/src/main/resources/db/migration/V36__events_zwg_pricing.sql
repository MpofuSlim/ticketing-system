-- TIC-180: whether an event also sells in ZWG, and how its ZWG prices are set
-- (owner decision, 2026-12-16). NULL = USD only, every existing event.
--   OFFICIAL_RATE: ZWG prices are the USD prices at InnBucks' official rate.
--   OWN_PRICES:    the organizer types a ZWG price per ticket type
--                  (seat-service seat_categories.zwg_price).
-- booking-service reads it live on every sale through the sales window.
SET LOCAL lock_timeout = '10s';

ALTER TABLE events ADD COLUMN zwg_pricing VARCHAR(20);
ALTER TABLE events ADD CONSTRAINT chk_events_zwg_pricing
    CHECK (zwg_pricing IS NULL OR zwg_pricing IN ('OFFICIAL_RATE', 'OWN_PRICES'));
