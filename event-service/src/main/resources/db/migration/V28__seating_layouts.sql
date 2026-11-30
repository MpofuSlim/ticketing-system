-- V28: the seating layout catalogue (TIC-1, TIC-34).
--
-- A VENUE is a place (National Sports Stadium, Reps Theatre). A LAYOUT is one
-- way of setting it out ("Football", "Concert, north stage"), or, from TIC-74,
-- a vehicle type ("60-seater, 2+2"). A layout has numbered VERSIONS; the one a
-- seating plan is pinned to (TIC-6) is an APPROVED version, which this database
-- never lets change, so an event that sells on a map keeps that map whatever
-- happens to the layout afterwards.
--
-- Owner: an organizer's own (owner_organizer_uuid, the same key every event is
-- owned by), or InnBucks' shared catalogue (NULL).
--
-- A version's content is one JSON document (sections, rows, units, gates),
-- written and validated by event-service (LayoutContentCodec, LayoutValidator).
-- The counts beside it are taken from the same document at save time, so a
-- list never has to parse it.
--
-- Additive: three new tables, nothing existing is touched.

SET LOCAL lock_timeout = '10s';

CREATE TABLE venues (
    venue_id              UUID              PRIMARY KEY,
    name                  VARCHAR(200)      NOT NULL,
    city                  VARCHAR(100),
    address               VARCHAR(300),
    latitude              DOUBLE PRECISION,
    longitude             DOUBLE PRECISION,
    owner_organizer_uuid  UUID,
    deleted_at            TIMESTAMP,
    version               BIGINT            NOT NULL DEFAULT 0,
    created_at            TIMESTAMP         NOT NULL,
    updated_at            TIMESTAMP,
    created_by            VARCHAR(255),
    updated_by            VARCHAR(255),
    CONSTRAINT chk_venues_coordinates
        CHECK ((latitude IS NULL) = (longitude IS NULL)
           AND (latitude IS NULL OR (latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180)))
);

CREATE INDEX idx_venues_owner ON venues (owner_organizer_uuid) WHERE deleted_at IS NULL;

CREATE TABLE seating_layouts (
    layout_id              UUID          PRIMARY KEY,
    kind                   VARCHAR(16)   NOT NULL,
    venue_id               UUID          REFERENCES venues (venue_id),
    name                   VARCHAR(120)  NOT NULL,
    owner_organizer_uuid   UUID,
    -- Where a copy came from (TIC-33). No foreign key: provenance, not a link.
    copied_from_version_id UUID,
    deleted_at             TIMESTAMP,
    version                BIGINT        NOT NULL DEFAULT 0,
    created_at             TIMESTAMP     NOT NULL,
    updated_at             TIMESTAMP,
    created_by             VARCHAR(255),
    updated_by             VARCHAR(255),
    CONSTRAINT chk_seating_layouts_kind CHECK (kind IN ('VENUE', 'VEHICLE')),
    -- A venue layout belongs to a venue; a vehicle layout to none.
    CONSTRAINT chk_seating_layouts_venue CHECK ((kind = 'VENUE') = (venue_id IS NOT NULL))
);

CREATE INDEX idx_seating_layouts_venue ON seating_layouts (venue_id) WHERE deleted_at IS NULL;
CREATE INDEX idx_seating_layouts_owner ON seating_layouts (owner_organizer_uuid) WHERE deleted_at IS NULL;

CREATE TABLE seating_layout_versions (
    version_id         UUID           PRIMARY KEY,
    layout_id          UUID           NOT NULL REFERENCES seating_layouts (layout_id),
    number             INTEGER        NOT NULL,
    status             VARCHAR(16)    NOT NULL,
    content            TEXT           NOT NULL,
    schema_version     INTEGER        NOT NULL,
    section_count      INTEGER        NOT NULL,
    seat_count         INTEGER        NOT NULL,
    unit_count         INTEGER        NOT NULL,
    standing_capacity  INTEGER        NOT NULL,
    total_capacity     INTEGER        NOT NULL,
    -- The map image (TIC-2): a storage key and its pixel size, all or nothing.
    image_key          VARCHAR(300),
    image_width        INTEGER,
    image_height       INTEGER,
    -- Review (TIC-12).
    submitted_at       TIMESTAMP,
    submitted_by       VARCHAR(255),
    decided_at         TIMESTAMP,
    decided_by         VARCHAR(255),
    rejection_reason   VARCHAR(1000),
    revision           BIGINT         NOT NULL DEFAULT 0,
    created_at         TIMESTAMP      NOT NULL,
    updated_at         TIMESTAMP,
    created_by         VARCHAR(255),
    updated_by         VARCHAR(255),
    CONSTRAINT uq_seating_layout_versions_number UNIQUE (layout_id, number),
    CONSTRAINT chk_seating_layout_versions_status
        CHECK (status IN ('DRAFT', 'SUBMITTED', 'APPROVED', 'REJECTED')),
    CONSTRAINT chk_seating_layout_versions_number CHECK (number >= 1),
    CONSTRAINT chk_seating_layout_versions_counts
        CHECK (section_count >= 0 AND seat_count >= 0 AND unit_count >= 0
           AND standing_capacity >= 0 AND total_capacity >= 0),
    CONSTRAINT chk_seating_layout_versions_image
        CHECK ((image_key IS NULL AND image_width IS NULL AND image_height IS NULL)
            -- IS NOT NULL spelled out: "image_width > 0" alone is NULL for a
            -- missing width, and a CHECK that is NULL passes.
            OR (image_key IS NOT NULL AND image_width IS NOT NULL AND image_height IS NOT NULL
                AND image_width > 0 AND image_height > 0)),
    -- A rejection always says why.
    CONSTRAINT chk_seating_layout_versions_rejection
        CHECK (status <> 'REJECTED' OR rejection_reason IS NOT NULL)
);

-- At most one version of a layout is being worked on (a draft, or one waiting
-- for review); approved and rejected versions are history.
CREATE UNIQUE INDEX uq_seating_layout_versions_open ON seating_layout_versions (layout_id)
    WHERE status IN ('DRAFT', 'SUBMITTED');

-- An APPROVED version never changes and is never deleted, whoever asks. A
-- SUBMITTED or REJECTED version keeps its content, image and place; only its
-- review columns move (TIC-12). Only a DRAFT's content can be edited.
CREATE FUNCTION seating_layout_versions_guard() RETURNS trigger AS $$
BEGIN
    IF OLD.status = 'APPROVED' THEN
        RAISE EXCEPTION 'An approved seating layout version can never change';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    IF NEW.layout_id <> OLD.layout_id OR NEW.number <> OLD.number THEN
        RAISE EXCEPTION 'A seating layout version never moves to another layout or number';
    END IF;
    IF OLD.status <> 'DRAFT' AND (NEW.content IS DISTINCT FROM OLD.content
            OR NEW.schema_version IS DISTINCT FROM OLD.schema_version
            OR NEW.image_key IS DISTINCT FROM OLD.image_key
            OR NEW.image_width IS DISTINCT FROM OLD.image_width
            OR NEW.image_height IS DISTINCT FROM OLD.image_height) THEN
        RAISE EXCEPTION 'Only a draft seating layout version can be edited';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER seating_layout_versions_guard
    BEFORE UPDATE OR DELETE ON seating_layout_versions
    FOR EACH ROW EXECUTE FUNCTION seating_layout_versions_guard();
