-- Seating plans and their stock (TIC-6).
--
-- A seating plan puts an event's tickets on an APPROVED seating layout version
-- (event-service, TIC-1/TIC-12). It is a list of blocks; each block sells one
-- ticket type (a seat-service category) on part of the map:
--   SECTION  a whole section: every seat of a seated section, every unit of a
--            units section, or a count of places on a standing section;
--   ROWS     some rows of a seated section;
--   SEATS    some seats of a seated section, by seat key (N1:A:12);
--   UNITS    some units of a units section, by unit code (sold whole).
-- How a block sells follows from its section's type: a standing section is a
-- count, a seated one by seat, a units one by unit.
--
-- Stock, per event:
--   seating_count_stock  one counter per count block (standing): capacity,
--                        sold and held, with sold + held never above capacity;
--   seating_claims       one row per seat or unit someone holds, bought or
--                        that is kept off sale. A seat with no row is free.
--                        uq_seating_claims_place refuses a second claim on the
--                        same place, so a seat can never be sold twice.
--
-- Nothing sells on a plan yet: no endpoint writes these tables (TIC-36 adds
-- them, TIC-40 the sale). Additive: new tables only; the previous image
-- ignores them.
SET LOCAL lock_timeout = '10s';

CREATE TABLE seating_plans (
    id                   UUID          PRIMARY KEY,
    event_id             UUID          NOT NULL,
    layout_version_id    UUID          NOT NULL,
    revision             BIGINT        NOT NULL,
    copied_from_event_id UUID,
    created_at           TIMESTAMP     NOT NULL,
    created_by           VARCHAR(254),
    updated_at           TIMESTAMP     NOT NULL,
    updated_by           VARCHAR(254),
    CONSTRAINT uq_seating_plans_event UNIQUE (event_id),
    CONSTRAINT chk_seating_plans_revision CHECK (revision >= 0)
);

CREATE INDEX idx_seating_plans_layout_version ON seating_plans (layout_version_id);

CREATE TABLE seating_plan_blocks (
    id            UUID         PRIMARY KEY,
    plan_id       UUID         NOT NULL REFERENCES seating_plans (id) ON DELETE CASCADE,
    position      INTEGER      NOT NULL,
    category_id   UUID         NOT NULL,
    kind          VARCHAR(16)  NOT NULL,
    section_code  VARCHAR(40)  NOT NULL,
    -- ROWS: the row labels, SEATS: the seat keys, UNITS: the unit codes; a
    -- JSON array of strings. NULL for SECTION.
    places        TEXT,
    -- A count block's places; NULL for every other block.
    capacity      INTEGER,
    -- How many places the block sells: its seats, its units, or its count.
    place_count   INTEGER      NOT NULL,
    CONSTRAINT uq_seating_plan_blocks_position UNIQUE (plan_id, position),
    CONSTRAINT chk_seating_plan_blocks_kind CHECK (kind IN ('SECTION', 'ROWS', 'SEATS', 'UNITS')),
    CONSTRAINT chk_seating_plan_blocks_position CHECK (position >= 0),
    CONSTRAINT chk_seating_plan_blocks_capacity CHECK (capacity IS NULL OR capacity > 0),
    CONSTRAINT chk_seating_plan_blocks_place_count CHECK (place_count > 0),
    CONSTRAINT chk_seating_plan_blocks_places
        CHECK ((kind = 'SECTION') = (places IS NULL))
);

CREATE INDEX idx_seating_plan_blocks_category ON seating_plan_blocks (category_id);

CREATE TABLE seating_count_stock (
    block_id   UUID     PRIMARY KEY REFERENCES seating_plan_blocks (id),
    event_id   UUID     NOT NULL,
    capacity   INTEGER  NOT NULL,
    sold       INTEGER  NOT NULL DEFAULT 0,
    held       INTEGER  NOT NULL DEFAULT 0,
    CONSTRAINT chk_seating_count_stock_capacity CHECK (capacity > 0),
    CONSTRAINT chk_seating_count_stock_sold CHECK (sold >= 0),
    CONSTRAINT chk_seating_count_stock_held CHECK (held >= 0),
    CONSTRAINT chk_seating_count_stock_fits CHECK (sold + held <= capacity)
);

CREATE INDEX idx_seating_count_stock_event ON seating_count_stock (event_id);

CREATE TABLE seating_claims (
    id               UUID          PRIMARY KEY,
    event_id         UUID          NOT NULL,
    place_key        VARCHAR(120)  NOT NULL,
    block_id         UUID          NOT NULL REFERENCES seating_plan_blocks (id),
    status           VARCHAR(16)   NOT NULL,
    booking_id       UUID          REFERENCES bookings (id),
    booking_item_id  UUID,
    held_until       TIMESTAMP,
    created_at       TIMESTAMP     NOT NULL,
    updated_at       TIMESTAMP     NOT NULL,
    CONSTRAINT uq_seating_claims_place UNIQUE (event_id, place_key),
    CONSTRAINT chk_seating_claims_status CHECK (status IN ('HELD', 'SOLD', 'BLOCKED')),
    CONSTRAINT chk_seating_claims_booking CHECK ((status = 'BLOCKED') = (booking_id IS NULL))
);

CREATE INDEX idx_seating_claims_booking ON seating_claims (booking_id) WHERE booking_id IS NOT NULL;
CREATE INDEX idx_seating_claims_block ON seating_claims (block_id);
