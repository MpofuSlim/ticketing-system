-- Fare types on a ticket type (TIC-75): Child, Concession, Disability and
-- Infant on a lap, sold on the SAME stock as the ticket type. A fare never has
-- its own stock: one ticket type keeps one stock, one seat count and one row
-- in the reports. A ticket with no fare is the ticket type's full price.
--
-- A paid fare is priced as a FIXED amount (charged as the lower of it and the
-- ticket's price after its price tier) or a PERCENT of that price (1 to 99).
-- An infant on a lap is always free (owner decision, 2026-12-02): no price
-- mode, no amount. booking-service keeps each ticket's fare name and price as
-- sold, so editing or removing a fare here never restates a sale.
--
-- ON DELETE CASCADE only matters to tests that hard-delete categories:
-- categories are only ever soft-deleted.
CREATE TABLE seat_category_fares (
    id           UUID           PRIMARY KEY,
    category_id  UUID           NOT NULL REFERENCES seat_categories (id) ON DELETE CASCADE,
    position     INTEGER        NOT NULL,
    fare_type    VARCHAR(20)    NOT NULL,
    name         VARCHAR(40)    NOT NULL,
    price_mode   VARCHAR(10),
    amount       NUMERIC(10, 2),
    percent      INTEGER,
    created_at   TIMESTAMP      NOT NULL,
    updated_at   TIMESTAMP,
    created_by   VARCHAR(255),
    updated_by   VARCHAR(255),
    CONSTRAINT uq_seat_category_fare_type UNIQUE (category_id, fare_type),
    CONSTRAINT chk_fare_type CHECK (fare_type IN ('CHILD', 'CONCESSION', 'DISABILITY', 'INFANT')),
    -- Every comparison is guarded with IS NOT NULL: a branch that comes out
    -- NULL makes the whole CHECK NULL, which Postgres accepts.
    CONSTRAINT chk_fare_price CHECK (
        (fare_type = 'INFANT' AND price_mode IS NULL AND amount IS NULL AND percent IS NULL)
        OR (fare_type <> 'INFANT' AND price_mode IS NOT NULL AND price_mode = 'FIXED'
            AND amount IS NOT NULL AND amount > 0 AND percent IS NULL)
        OR (fare_type <> 'INFANT' AND price_mode IS NOT NULL AND price_mode = 'PERCENT'
            AND percent IS NOT NULL AND percent BETWEEN 1 AND 99 AND amount IS NULL)
    )
);

CREATE INDEX idx_seat_category_fares_category ON seat_category_fares (category_id, position);

-- A fare change is a price change, so it goes on the record (V11).
ALTER TABLE seat_category_price_changes DROP CONSTRAINT chk_price_change_type;
ALTER TABLE seat_category_price_changes ADD CONSTRAINT chk_price_change_type
    CHECK (change_type IN ('CREATED', 'PRICE_CHANGED', 'TIERS_CHANGED', 'FARES_CHANGED'));
