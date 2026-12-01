-- TIC-133: a colour per ticket type on a seating plan, so the Foundry portal,
-- the Super app and Ticketize web draw the same ticket type in the same colour.
-- A JSON object of seat-service category id to "#rrggbb"; NULL = none set.
-- Display only: nothing that sells reads it.
ALTER TABLE seating_plans ADD COLUMN category_colours TEXT;
