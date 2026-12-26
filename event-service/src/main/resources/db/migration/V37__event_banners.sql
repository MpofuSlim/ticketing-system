-- Banner images, each stored once however many events show it.
--
-- The dates of a series show their template's banner, and until now each held a
-- copy of its bytes in events.banner_image. A banner set or copied from here on
-- is one row of event_banners, keyed by the SHA-256 of its bytes, and an event
-- names it in events.banner_key.
--
-- Nothing is moved here: the bytes an event already holds stay where they are
-- and are still read there (a non-null banner_image is what the event shows).
-- They move to event_banners when their event's banner is next set, or first
-- copied onto a date. So this is one new table and one empty column, and an
-- older image keeps showing every banner uploaded before it.
SET LOCAL lock_timeout = '10s';

CREATE TABLE event_banners (
    banner_key  VARCHAR(64)  PRIMARY KEY,
    bytes       BYTEA        NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT (now() AT TIME ZONE 'UTC'),
    CONSTRAINT chk_event_banners_key CHECK (banner_key ~ '^[0-9a-f]{64}$')
);

ALTER TABLE events
    ADD COLUMN banner_key VARCHAR(64)
        CONSTRAINT fk_events_banner REFERENCES event_banners (banner_key);

CREATE INDEX idx_events_banner_key ON events (banner_key) WHERE banner_key IS NOT NULL;
