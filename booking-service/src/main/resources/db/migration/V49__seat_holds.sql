-- Keeping single seats off sale (TIC-7). A kept-off-sale seat is a BLOCKED
-- seating claim (V38), which a sale already treats as taken and the public
-- availability already shows as unavailable. Nothing could write one before.
--
-- The claim now says why and who, and every hold and release is kept in
-- seating_hold_events, append-only: who changed which seat's sale, when and why.
SET LOCAL lock_timeout = '10s';

ALTER TABLE seating_claims
    ADD COLUMN hold_reason VARCHAR(200),
    ADD COLUMN held_by     VARCHAR(254);

CREATE TABLE seating_hold_events (
    id          UUID          PRIMARY KEY,
    event_id    UUID          NOT NULL,
    place_key   VARCHAR(120)  NOT NULL,
    block_id    UUID          NOT NULL,
    action      VARCHAR(8)    NOT NULL,
    reason      VARCHAR(200),
    actor       VARCHAR(254)  NOT NULL,
    at          TIMESTAMP     NOT NULL,
    CONSTRAINT chk_seating_hold_events_action CHECK (action IN ('HOLD', 'RELEASE'))
);

CREATE INDEX idx_seating_hold_events_event ON seating_hold_events (event_id, at DESC);

-- The record is never rewritten or removed, whoever asks.
CREATE FUNCTION seating_hold_events_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'seating_hold_events is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_seating_hold_events_append_only
    BEFORE UPDATE OR DELETE ON seating_hold_events
    FOR EACH ROW EXECUTE FUNCTION seating_hold_events_append_only();
