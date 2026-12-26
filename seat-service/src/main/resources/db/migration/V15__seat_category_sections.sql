-- A ticket type's sections, one small row each: the label, how many seats it
-- has and an optional image.
--
-- Until now a section was a row per seat in `seats`, counted back on every
-- listing. Tickets are sold by count, or from booking-service's seating plan,
-- and never from those rows, so a ticket type made from here on has none. The
-- rows of the ticket types that already exist stay: the image before this one
-- lists their sections from them.
--
-- position is the order the organizer listed the sections in. ON DELETE
-- CASCADE only matters to tests that hard-delete categories: categories are
-- only ever soft-deleted.
SET LOCAL lock_timeout = '10s';

CREATE TABLE seat_category_sections (
    id           UUID          PRIMARY KEY,
    category_id  UUID          NOT NULL REFERENCES seat_categories (id) ON DELETE CASCADE,
    position     INTEGER       NOT NULL,
    label        VARCHAR(255)  NOT NULL,
    seat_count   INTEGER       NOT NULL,
    image_url    VARCHAR(1024),
    CONSTRAINT uq_seat_category_sections_position UNIQUE (category_id, position),
    CONSTRAINT uq_seat_category_sections_label UNIQUE (category_id, label),
    CONSTRAINT chk_seat_category_sections_seat_count CHECK (seat_count > 0)
);

-- The sections as SeatRepository.countSections counts them, in its order.
INSERT INTO seat_category_sections (id, category_id, position, label, seat_count, image_url)
SELECT gen_random_uuid(), category_id,
       row_number() OVER (PARTITION BY category_id ORDER BY first_seat_at, row_label) - 1,
       row_label, seat_count, image_url
FROM (SELECT category_id, row_label, COUNT(*) AS seat_count, MAX(section_image_url) AS image_url,
             MIN(created_at) AS first_seat_at
      FROM seats
      GROUP BY category_id, row_label) counted;

-- A deleted ticket type is listed by nothing and keeps its sections above.
DELETE FROM seats s USING seat_categories c WHERE c.id = s.category_id AND c.deleted;
