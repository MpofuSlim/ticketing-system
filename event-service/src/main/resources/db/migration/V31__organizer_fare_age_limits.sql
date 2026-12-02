-- An organizer's age limits for the Child and Infant fares (TIC-75, owner
-- decision 2026-12-02: set once per organizer, used by all their events).
-- An infant on a lap is aged 0 to infant_max_age; a child is aged
-- infant_max_age + 1 to child_max_age. Shown to buyers with the fares, not
-- checked at booking: nothing knows a passenger's age until passenger
-- details exist (BE-V1, TIC-82).
--
-- An organizer with no row uses the defaults in FareAgeLimitsService (infant
-- under 2, child 2 to 11).
CREATE TABLE organizer_fare_age_limits (
    organizer_uuid  UUID          PRIMARY KEY,
    infant_max_age  SMALLINT      NOT NULL,
    child_max_age   SMALLINT      NOT NULL,
    updated_at      TIMESTAMP     NOT NULL,
    updated_by      VARCHAR(255),
    CONSTRAINT chk_fare_age_infant CHECK (infant_max_age BETWEEN 0 AND 4),
    CONSTRAINT chk_fare_age_child CHECK (child_max_age BETWEEN 2 AND 17),
    CONSTRAINT chk_fare_age_order CHECK (infant_max_age < child_max_age)
);
