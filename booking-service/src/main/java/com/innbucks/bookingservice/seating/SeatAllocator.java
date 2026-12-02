package com.innbucks.bookingservice.seating;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Picks the places for a booking on a seating plan (TIC-40): pure, no I/O, so
 * every rule is unit-tested. {@link SeatingSale} hands it each candidate
 * block's free places, read under the ticket types' seating locks, and
 * applies what it chose.
 *
 * <p>A ticket that names its seat or unit gets exactly that place, or the
 * whole booking is {@link SeatTaken} (with up to {@value #NEARBY} free seats
 * nearby). The others are grouped by ticket type and section (a ticket that names
 * no section joins its type's "anywhere" group). Groups that name a section
 * are placed first, so a ticket asking for anywhere never takes the last seat
 * a ticket asking for that section needed. Each group, in plan order:
 * <ol>
 *   <li>one block that seats the whole group together: a count block with
 *       room, or one row (a units section counts as one row) with that many
 *       free places side by side;</li>
 *   <li>else one block with room for the whole group, its first free places;</li>
 *   <li>else the free places of every candidate block, in plan order.</li>
 * </ol>
 * Not enough free places at all is {@link SoldOut}. "Side by side" means
 * next to each other among the row's sellable seats, so a removed or crew
 * seat between two free ones does not separate them, but an aisle does: a
 * {@link Stock}'s rows come already split at every aisle (TIC-132).
 */
final class SeatAllocator {

    private SeatAllocator() {
    }

    /**
     * One requested ticket: its position in the request, its ticket type, the
     * section it asks for (or null), and the seat or unit it names (or null),
     * as the map spells its key.
     */
    record Want(int index, UUID categoryId, String sectionCode, String placeKey) {

        Want(int index, UUID categoryId, String sectionCode) {
            this(index, categoryId, sectionCode, null);
        }
    }

    /** Where one ticket goes: its block, its section, and its seat or unit (null on a count block). */
    record Placement(UUID blockId, String sectionCode, String placeKey) {
    }

    /** Not enough free places for a group; {@code sectionCode} null when it asked for anywhere. */
    static final class SoldOut extends RuntimeException {
        private final transient UUID categoryId;
        private final String sectionCode;

        SoldOut(UUID categoryId, String sectionCode) {
            super("sold out", null, false, false);
            this.categoryId = categoryId;
            this.sectionCode = sectionCode;
        }

        UUID categoryId() {
            return categoryId;
        }

        String sectionCode() {
            return sectionCode;
        }
    }

    /** Named seats someone else holds; {@code nearby} are free seats of the same type close to the first. */
    static final class SeatTaken extends RuntimeException {
        private final List<String> taken;
        private final List<String> nearby;

        SeatTaken(List<String> taken, List<String> nearby) {
            super("seat taken", null, false, false);
            this.taken = List.copyOf(taken);
            this.nearby = List.copyOf(nearby);
        }

        List<String> taken() {
            return taken;
        }

        List<String> nearby() {
            return nearby;
        }
    }

    /** How many free seats a {@link SeatTaken} suggests. */
    static final int NEARBY = 5;

    /**
     * One block's free places. A count block has {@code free} places; a block
     * sold by seat has runs of place keys (every sellable place, in map order,
     * a row split wherever an aisle falls) and the set of those already taken.
     */
    static final class Stock {
        final UUID blockId;
        final UUID categoryId;
        final String sectionCode;
        final boolean count;
        private int free;
        private final List<List<String>> rows;
        private final Set<String> taken;
        /** A vehicle deck's seats' grid places (TIC-74), key to {row, column}; empty elsewhere. */
        private final Map<String, int[]> grid;

        private Stock(UUID blockId, UUID categoryId, String sectionCode, boolean count, int free,
                      List<List<String>> rows, Set<String> taken) {
            this(blockId, categoryId, sectionCode, count, free, rows, taken, Map.of());
        }

        private Stock(UUID blockId, UUID categoryId, String sectionCode, boolean count, int free,
                      List<List<String>> rows, Set<String> taken, Map<String, int[]> grid) {
            this.grid = grid;
            this.blockId = blockId;
            this.categoryId = categoryId;
            this.sectionCode = sectionCode;
            this.count = count;
            this.free = free;
            this.rows = rows;
            this.taken = taken;
        }

        static Stock count(UUID blockId, UUID categoryId, String sectionCode, int free) {
            return new Stock(blockId, categoryId, sectionCode, true, Math.max(0, free), List.of(), Set.of());
        }

        static Stock seats(UUID blockId, UUID categoryId, String sectionCode, List<List<String>> rows,
                           Set<String> taken) {
            return seats(blockId, categoryId, sectionCode, rows, taken, Map.of());
        }

        /** A vehicle deck's block (TIC-74): {@code grid} gives each seat's row and column, for nearby seats. */
        static Stock seats(UUID blockId, UUID categoryId, String sectionCode, List<List<String>> rows,
                           Set<String> taken, Map<String, int[]> grid) {
            int free = 0;
            for (List<String> row : rows) {
                for (String key : row) {
                    if (!taken.contains(key)) {
                        free++;
                    }
                }
            }
            return new Stock(blockId, categoryId, sectionCode, false, free, rows, new HashSet<>(taken), grid);
        }

        int free() {
            return free;
        }

        /** The first {@code n} free places side by side in one row, or null. */
        private List<String> together(int n) {
            for (List<String> row : rows) {
                int run = 0;
                for (int i = 0; i < row.size(); i++) {
                    run = taken.contains(row.get(i)) ? 0 : run + 1;
                    if (run == n) {
                        return List.copyOf(row.subList(i - n + 1, i + 1));
                    }
                }
            }
            return null;
        }

        /** Up to {@code n} free places, in row order. */
        private List<String> firstFree(int n) {
            List<String> out = new ArrayList<>(n);
            for (List<String> row : rows) {
                for (String key : row) {
                    if (out.size() == n) {
                        return out;
                    }
                    if (!taken.contains(key)) {
                        out.add(key);
                    }
                }
            }
            return out;
        }

        private List<Placement> take(List<String> keys) {
            List<Placement> out = new ArrayList<>(keys.size());
            for (String key : keys) {
                taken.add(key);
                out.add(new Placement(blockId, sectionCode, key));
            }
            free -= keys.size();
            return out;
        }

        private boolean holds(String key) {
            for (List<String> row : rows) {
                if (row.contains(key)) {
                    return true;
                }
            }
            return false;
        }

        private boolean isTaken(String key) {
            return taken.contains(key);
        }

        private List<Placement> takeCount(int n) {
            List<Placement> out = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                out.add(new Placement(blockId, sectionCode, null));
            }
            free -= n;
            return out;
        }
    }

    /**
     * Places every wanted ticket.
     *
     * @param wants  the tickets, each with its index in the request
     * @param stocks every block that sells the wanted ticket types, in plan order
     * @return one placement per ticket, by request index
     * @throws SoldOut when a group does not fit
     */
    static Placement[] allocate(List<Want> wants, List<Stock> stocks) {
        Map<String, List<Want>> withSection = new LinkedHashMap<>();
        Map<String, List<Want>> anywhere = new LinkedHashMap<>();
        int size = 0;
        for (Want w : wants) {
            size = Math.max(size, w.index() + 1);
        }
        Placement[] out = new Placement[size];

        // Named seats first: each must be in one of its type's seat blocks and
        // free. Any that is not refuses the whole booking, naming every seat
        // that is gone and a few free ones near the first.
        List<String> gone = new ArrayList<>();
        Map<Integer, Stock> namedIn = new LinkedHashMap<>();
        Set<String> named = new HashSet<>();
        for (Want w : wants) {
            if (w.placeKey() == null) {
                continue;
            }
            named.add(w.placeKey());
            Stock home = stocks.stream()
                    .filter(s -> !s.count && s.categoryId.equals(w.categoryId()) && s.holds(w.placeKey()))
                    .findFirst().orElse(null);
            if (home == null || home.isTaken(w.placeKey())) {
                gone.add(w.placeKey());
            } else {
                namedIn.put(w.index(), home);
            }
        }
        if (!gone.isEmpty()) {
            Want first = wants.stream().filter(w -> gone.get(0).equals(w.placeKey())).findFirst().orElseThrow();
            throw new SeatTaken(gone, nearby(stocks, first.categoryId(), gone.get(0), named));
        }
        for (Want w : wants) {
            if (w.placeKey() != null) {
                out[w.index()] = namedIn.get(w.index()).take(List.of(w.placeKey())).get(0);
            }
        }

        for (Want w : wants) {
            if (w.placeKey() != null) {
                continue;
            }
            String section = w.sectionCode() == null ? null : w.sectionCode().trim().toUpperCase(Locale.ROOT);
            String key = w.categoryId() + "|" + (section == null ? "" : section);
            (section == null ? anywhere : withSection).computeIfAbsent(key, k -> new ArrayList<>()).add(w);
        }
        for (Map<String, List<Want>> groups : List.of(withSection, anywhere)) {
            for (List<Want> group : groups.values()) {
                Want first = group.get(0);
                List<Stock> candidates = stocks.stream()
                        .filter(s -> s.categoryId.equals(first.categoryId()))
                        .filter(s -> first.sectionCode() == null
                                || s.sectionCode.equalsIgnoreCase(first.sectionCode().trim()))
                        .toList();
                List<Placement> placed = place(group.size(), candidates);
                if (placed == null) {
                    throw new SoldOut(first.categoryId(),
                            first.sectionCode() == null ? null : first.sectionCode().trim());
                }
                for (int i = 0; i < group.size(); i++) {
                    out[group.get(i).index()] = placed.get(i);
                }
            }
        }
        return out;
    }

    /**
     * Up to {@value #NEARBY} free seats of the type near {@code key}, in the
     * same section: the same row first, on the same side of any aisle first
     * (TIC-132), nearest seat first, then the rows before and after it,
     * nearest row first. Seats named in the request are left out. A unit's
     * "row" is its section's units.
     */
    static List<String> nearby(List<Stock> stocks, UUID categoryId, String key, Set<String> exclude) {
        String[] target = key.split(":", -1);
        List<String> rowOrder = new ArrayList<>();
        record Free(String key, int row, int run, int position) {
        }
        List<Free> free = new ArrayList<>();
        int targetRow = -1;
        int targetRun = -1;
        int targetPosition = -1;
        int run = -1;
        for (Stock s : stocks) {
            if (s.count || !s.categoryId.equals(categoryId) || !s.sectionCode.equalsIgnoreCase(target[0])) {
                continue;
            }
            for (List<String> row : s.rows) {
                run++;
                for (int i = 0; i < row.size(); i++) {
                    String k = row.get(i);
                    String[] parts = k.split(":", -1);
                    int[] place = s.grid.get(k);
                    int rowIndex;
                    int position;
                    if (place != null) {
                        // A vehicle seat: its grid row, then its column (TIC-74).
                        rowIndex = place[0];
                        position = place[1];
                    } else {
                        String rowLabel = parts.length == 3 ? parts[1] : "";
                        rowIndex = rowOrder.indexOf(rowLabel);
                        if (rowIndex < 0) {
                            rowOrder.add(rowLabel);
                            rowIndex = rowOrder.size() - 1;
                        }
                        position = parts.length == 3 ? number(parts[2], i) : i;
                    }
                    if (k.equals(key)) {
                        targetRow = rowIndex;
                        targetRun = run;
                        targetPosition = position;
                    }
                    if (!s.taken.contains(k) && !exclude.contains(k)) {
                        free.add(new Free(k, rowIndex, run, position));
                    }
                }
            }
        }
        if (targetRow < 0) {
            return free.stream().limit(NEARBY).map(Free::key).toList();
        }
        int r = targetRow;
        int side = targetRun;
        int p = targetPosition;
        return free.stream()
                .sorted(java.util.Comparator.<Free>comparingInt(f -> Math.abs(f.row() - r))
                        .thenComparingInt(f -> f.run() == side ? 0 : 1)
                        .thenComparingInt(f -> Math.abs(f.position() - p))
                        .thenComparingInt(Free::position))
                .limit(NEARBY).map(Free::key).toList();
    }

    private static int number(String text, int fallback) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static List<Placement> place(int n, List<Stock> candidates) {
        for (Stock s : candidates) {
            if (s.count) {
                if (s.free >= n) {
                    return s.takeCount(n);
                }
            } else {
                List<String> run = s.together(n);
                if (run != null) {
                    return s.take(run);
                }
            }
        }
        for (Stock s : candidates) {
            if (!s.count && s.free >= n) {
                return s.take(s.firstFree(n));
            }
        }
        int total = candidates.stream().mapToInt(Stock::free).sum();
        if (total < n) {
            return null;
        }
        List<Placement> out = new ArrayList<>(n);
        for (Stock s : candidates) {
            int want = Math.min(n - out.size(), s.free);
            if (want <= 0) {
                continue;
            }
            out.addAll(s.count ? s.takeCount(want) : s.take(s.firstFree(want)));
        }
        return out;
    }
}
