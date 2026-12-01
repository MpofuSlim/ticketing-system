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
 * <p>The tickets are grouped by ticket type and section (a ticket that names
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
 * seat between two free ones does not separate them.
 */
final class SeatAllocator {

    private SeatAllocator() {
    }

    /** One requested ticket: its position in the request, its ticket type, the section it asks for (or null). */
    record Want(int index, UUID categoryId, String sectionCode) {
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

    /**
     * One block's free places. A count block has {@code free} places; a block
     * sold by seat has rows of place keys (every sellable place, in map order)
     * and the set of those already taken.
     */
    static final class Stock {
        final UUID blockId;
        final UUID categoryId;
        final String sectionCode;
        final boolean count;
        private int free;
        private final List<List<String>> rows;
        private final Set<String> taken;

        private Stock(UUID blockId, UUID categoryId, String sectionCode, boolean count, int free,
                      List<List<String>> rows, Set<String> taken) {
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
            int free = 0;
            for (List<String> row : rows) {
                for (String key : row) {
                    if (!taken.contains(key)) {
                        free++;
                    }
                }
            }
            return new Stock(blockId, categoryId, sectionCode, false, free, rows, new HashSet<>(taken));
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
            String section = w.sectionCode() == null ? null : w.sectionCode().trim().toUpperCase(Locale.ROOT);
            String key = w.categoryId() + "|" + (section == null ? "" : section);
            (section == null ? anywhere : withSection).computeIfAbsent(key, k -> new ArrayList<>()).add(w);
        }
        Placement[] out = new Placement[size];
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
