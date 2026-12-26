-- Run this right after putting event-service back to an image older than V37.
--
-- Since V37 a banner's bytes are stored once in event_banners and an event names
-- them in banner_key. An older image reads events.banner_image only, so banners
-- set since V37, and the dates a series made since, have no picture there. This
-- gives each event its own copy again and forgets the key, which is how every
-- event was before V37. Running it twice changes nothing, and nothing needs
-- undoing when the newer image comes back.
--
--   kubectl -n ticketing exec -i postgres-0 -- \
--     psql -U postgres -d event_service -v ON_ERROR_STOP=1 < scripts/restore-event-banners.sql
UPDATE events e
SET banner_image = COALESCE(e.banner_image, b.bytes),
    banner_key = NULL
FROM event_banners b
WHERE b.banner_key = e.banner_key
  AND NOT e.deleted;
