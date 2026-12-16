-- V50: the currency of a booking (TIC-180, selling tickets in ZWG).
--
-- currency    -- the currency every amount on the booking is in (total,
--                discount, add-ons, each ticket's price): the cell's (USD on
--                the ZW cell) or ZWG. Fixed when the tickets are held. Written
--                on every booking made from now on, USD included; NULL on every
--                row made before V50, which is in the cell's currency.
-- zwg_pricing -- how a ZWG booking was priced: OFFICIAL_RATE (USD x InnRewards'
--                official rate) or OWN_PRICES (the organizer's ZWG price per
--                ticket type). NULL on a USD booking.
-- fx_rate     -- the official rate used (ZWG per 1 USD), and InnRewards' id
-- fx_rate_id     for it. NULL unless zwg_pricing is OFFICIAL_RATE.
--
-- Every column is nullable with no default, so ADD COLUMN is catalog-only (no
-- table rewrite). The CHECKs are added NOT VALID and then validated, as V25
-- does; the scan finds only NULLs. bookings is written on every booking,
-- confirm and cancel, so fail fast rather than queue behind live writers; a
-- failed attempt is retried on the next rollout.
SET LOCAL lock_timeout = '10s';

ALTER TABLE bookings
    ADD COLUMN currency    VARCHAR(3),
    ADD COLUMN zwg_pricing VARCHAR(20),
    ADD COLUMN fx_rate     NUMERIC(19, 6),
    ADD COLUMN fx_rate_id  UUID;

ALTER TABLE bookings ADD CONSTRAINT chk_bookings_zwg_pricing
    CHECK ((currency = 'ZWG') = (zwg_pricing IS NOT NULL)
           AND (zwg_pricing IS NULL OR zwg_pricing IN ('OFFICIAL_RATE', 'OWN_PRICES'))) NOT VALID;

ALTER TABLE bookings ADD CONSTRAINT chk_bookings_fx_rate
    CHECK ((fx_rate IS NULL) = (zwg_pricing IS DISTINCT FROM 'OFFICIAL_RATE')
           AND (fx_rate IS NULL OR fx_rate > 0)) NOT VALID;

ALTER TABLE bookings VALIDATE CONSTRAINT chk_bookings_zwg_pricing;
ALTER TABLE bookings VALIDATE CONSTRAINT chk_bookings_fx_rate;
