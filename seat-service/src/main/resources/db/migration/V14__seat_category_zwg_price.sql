-- TIC-180: a ticket type's own ZWG price (owner decision, 2026-12-16).
--
-- Used only when the event sells in ZWG at the organizer's own prices
-- (event-service events.zwg_pricing = 'OWN_PRICES'). NULL = no own ZWG price.
-- booking-service works every other ZWG amount of the ticket type (price
-- tiers, fixed fares, add-ons, fixed promo discounts) from the ratio of this
-- price to the USD price.
SET LOCAL lock_timeout = '10s';

ALTER TABLE seat_categories ADD COLUMN zwg_price NUMERIC(10,2);
ALTER TABLE seat_categories ADD CONSTRAINT chk_seat_categories_zwg_price
    CHECK (zwg_price IS NULL OR zwg_price > 0);

-- A change of the ZWG price goes on the price record like every other price
-- change: old_price / new_price hold the ZWG amounts for this type.
ALTER TABLE seat_category_price_changes DROP CONSTRAINT chk_price_change_type;
ALTER TABLE seat_category_price_changes ADD CONSTRAINT chk_price_change_type
    CHECK (change_type IN ('CREATED', 'PRICE_CHANGED', 'TIERS_CHANGED', 'FARES_CHANGED', 'ZWG_PRICE_CHANGED'));
