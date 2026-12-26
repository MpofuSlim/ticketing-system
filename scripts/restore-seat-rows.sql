-- Run this ONLY before putting seat-service back to an image older than V15.
--
-- Since V15 a ticket type keeps one row per section (seat_category_sections)
-- and no row per seat. An older image lists sections from the seat rows, and
-- event-service adds those sections up before it lets an event's capacity go
-- down. This gives every ticket type made since V15 the rows the older image
-- expects. A ticket type that already has rows is left alone, so running it
-- twice changes nothing. Bookings never read these rows.
--
--   kubectl -n ticketing exec -i postgres-0 -- \
--     psql -U postgres -d seat_service -v ON_ERROR_STOP=1 < scripts/restore-seat-rows.sql
INSERT INTO seats (id, category_id, row_label, section_image_url, seat_number, status, version, created_at)
SELECT gen_random_uuid(), s.category_id, s.label, s.image_url, n, 'AVAILABLE', 0,
       (now() AT TIME ZONE 'UTC') + s.position * interval '1 millisecond'
FROM seat_category_sections s
JOIN seat_categories c ON c.id = s.category_id AND NOT c.deleted
CROSS JOIN LATERAL generate_series(1, s.seat_count) n
WHERE NOT EXISTS (SELECT 1 FROM seats x WHERE x.category_id = s.category_id);
