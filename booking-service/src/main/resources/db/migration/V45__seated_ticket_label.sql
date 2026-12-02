-- TIC-74: where a ticket sold on a vehicle's seating plan sits, as it is
-- printed ("Seat 12", "Upper deck, Seat 12"), written once at the sale.
-- A vehicle seat key (L:12) has the same shape as a unit key (VIP:T4), and
-- whether the vehicle has two decks is known only from the map, so the label
-- is kept rather than worked out again. NULL on every other ticket, which
-- keeps printing its place as before.
ALTER TABLE booking_items ADD COLUMN seat_label VARCHAR(80);
