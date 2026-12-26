package com.innbucks.bookingservice.idempotency;

import java.util.Optional;

/**
 * Where {@link IdempotencyFilter} keeps its keys: reserved while a request
 * runs, then the booking it made. Every entry ends by itself.
 */
public interface IdempotencyStore {

    Optional<IdempotencyEntry> get(String key);

    /** Atomic SET-NX. Returns true iff the slot was empty and is now reserved. */
    boolean tryReserve(String key, long ttlSeconds);

    /** The key made this booking; replaces the reservation. */
    void putMade(String key, String confirmationNumber, long ttlSeconds);

    /** Removes the entry at {@code key}; safe to call when nothing is stored. */
    void release(String key);

    /**
     * Charges {@code bytes} to a budget's current window and answers whether
     * they fit under {@code maxBytes}. A charge that does not fit is not kept.
     * The window's counter lives two windows, so what the budget's entries hold
     * at once is at most twice {@code maxBytes}.
     */
    boolean claimBudget(Budget budget, long bytes, long maxBytes, long windowSeconds);

    /** Whose entries share the bytes, and the key prefix of their counters. */
    enum Budget {
        /** Entries kept for a day: signed-in callers'. */
        DAY("idem:day-bytes:"),
        /** Entries kept for minutes: guests', and a signed-in caller's once the day's budget is used up. */
        BRIEF("idem:guest-bytes:");

        final String prefix;

        Budget(String prefix) {
            this.prefix = prefix;
        }
    }
}
