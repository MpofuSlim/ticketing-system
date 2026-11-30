-- V37: an event cancelled or postponed by its organizer (TIC-58).
--
-- cancel_reason gains two values, neither ever resurrected by a late payment:
--   ORGANIZER_CANCELLED   the event was cancelled; the buyer is refunded in full.
--   POSTPONEMENT_REFUND   the event was postponed and the buyer asked for their
--                         money back inside the organizer's refund window.
--
-- booking_refunds: what each buyer is owed, one row per booking (TIC-58 writes
-- them OWED; TIC-59 pays them and adds its statuses). amount is what the buyer
-- paid in money (cash_amount, else total_amount); points_used is any loyalty
-- points they paid with, to be given back. refunded_by says who pays it back:
-- INNBUCKS for every online payment (the money is in InnBucks' account),
-- ORGANIZER for box office cash (the organizer holds it). reason:
--   EVENT_CANCELLED     the booking was paid when the event was cancelled;
--   EVENT_POSTPONED     the buyer asked inside the postponement refund window;
--   PAID_AFTER_CANCEL   a payment landed after the event was cancelled (no ticket).
--
-- event_cancellations: one row per cancelled event booking-service knows of,
-- written when event-service hands the cancellation over or when the catch-up
-- job reads it. The job works through each event's bookings in short batches
-- until none is left, and looks again for two days (a booking created in the
-- instant before the cancel committed).
--
-- Additive: two new tables and a wider CHECK; the previous image ignores them.
SET LOCAL lock_timeout = '10s';

ALTER TABLE bookings DROP CONSTRAINT chk_bookings_cancel_reason;
ALTER TABLE bookings ADD CONSTRAINT chk_bookings_cancel_reason
    CHECK (cancel_reason IN ('EXPIRED', 'CUSTOMER_CANCELLED', 'BUYER_RELEASED', 'ADMIN_REVERSED',
                             'CASH_VOIDED', 'ORGANIZER_CANCELLED', 'POSTPONEMENT_REFUND')) NOT VALID;
ALTER TABLE bookings VALIDATE CONSTRAINT chk_bookings_cancel_reason;

CREATE TABLE booking_refunds (
    id                   UUID           PRIMARY KEY,
    booking_id           UUID           NOT NULL REFERENCES bookings (id),
    event_id             UUID           NOT NULL,
    organizer_uuid       UUID,
    event_title          VARCHAR(255),
    confirmation_number  VARCHAR(64),
    amount               NUMERIC(12, 2) NOT NULL,
    currency             VARCHAR(3)     NOT NULL,
    points_used          NUMERIC(18, 4),
    payment_rail         VARCHAR(32),
    reason               VARCHAR(24)    NOT NULL,
    refunded_by          VARCHAR(16)    NOT NULL,
    status               VARCHAR(16)    NOT NULL,
    created_at           TIMESTAMP      NOT NULL,
    created_by           VARCHAR(254),
    CONSTRAINT uq_booking_refunds_booking UNIQUE (booking_id),
    CONSTRAINT chk_booking_refunds_amount CHECK (amount >= 0),
    CONSTRAINT chk_booking_refunds_reason
        CHECK (reason IN ('EVENT_CANCELLED', 'EVENT_POSTPONED', 'PAID_AFTER_CANCEL')),
    CONSTRAINT chk_booking_refunds_refunded_by CHECK (refunded_by IN ('INNBUCKS', 'ORGANIZER')),
    CONSTRAINT chk_booking_refunds_status CHECK (status IN ('OWED'))
);

CREATE INDEX idx_booking_refunds_event ON booking_refunds (event_id, created_at);
CREATE INDEX idx_booking_refunds_organizer ON booking_refunds (organizer_uuid, created_at);
CREATE INDEX idx_booking_refunds_created ON booking_refunds (created_at, id);

CREATE TABLE event_cancellations (
    event_id            UUID          PRIMARY KEY,
    organizer_uuid      UUID,
    title               VARCHAR(255),
    start_date_time     TIMESTAMP,
    cancelled_at        TIMESTAMP     NOT NULL,
    reason              VARCHAR(1000),
    received_at         TIMESTAMP     NOT NULL,
    completed_at        TIMESTAMP,
    bookings_cancelled  BIGINT        NOT NULL DEFAULT 0,
    refunds_owed        BIGINT        NOT NULL DEFAULT 0
);

CREATE INDEX idx_event_cancellations_cancelled_at ON event_cancellations (cancelled_at);
