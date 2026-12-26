package com.innbucks.eventservice.upload;

import com.innbucks.eventservice.exception.ApiProblemException;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Where uploaded images wait for their turn.
 *
 * <p>An upload holds a request thread from the moment it arrives, and up to 10
 * MB of memory from the moment its file is read. Every other request of the
 * service needs both, event pages and the question each booking asks before it
 * sells among them, so a line has a length: {@code atOnce} uploads are worked
 * on, {@code places} are here in all, and {@code ofOneAccount} of them can be
 * one account's. The work reads the file, so a file is in memory only while it
 * has its turn.
 *
 * <p>An upload that finds no place is told so at once, and one whose turn does
 * not come within {@code patience} then ({@link #IMAGE_BUSY}: 429 for an
 * account's own uploads, 503 for everybody's). Nothing was done with it.
 */
public final class UploadLine {

    public static final String IMAGE_BUSY = "IMAGE_BUSY";

    static final int PLACES = 32;
    static final int OF_ONE_ACCOUNT = 16;
    static final Duration PATIENCE = Duration.ofSeconds(20);

    /**
     * Event and series banners, stored as they were sent. A write holds one of
     * the service's 10 database connections, so most are left for the rest.
     * Declared after what it is made from.
     */
    public static final UploadLine BANNERS = new UploadLine(3);

    private final Semaphore turns;
    private final int places;
    private final int ofOneAccount;
    private final Duration patience;

    /** How many uploads each account has here; guarded by {@code this}. */
    private final Map<Object, Integer> here = new HashMap<>();
    private int inAll;

    public UploadLine(int atOnce) {
        this(atOnce, PLACES, OF_ONE_ACCOUNT, PATIENCE);
    }

    UploadLine(int atOnce, int places, int ofOneAccount, Duration patience) {
        this.turns = new Semaphore(atOnce, true);
        this.places = places;
        this.ofOneAccount = ofOneAccount;
        this.patience = patience;
    }

    /** Runs {@code upload} when its turn comes, in the order uploads arrived. Take no transaction in with you. */
    public <T> T inTurn(Object account, Supplier<T> upload) {
        Object whose = account == null ? "unknown" : account;
        enter(whose);
        try {
            if (!turnComes()) {
                throw busy();
            }
            try {
                return upload.get();
            } finally {
                turns.release();
            }
        } finally {
            leave(whose);
        }
    }

    private synchronized void enter(Object account) {
        if (here.getOrDefault(account, 0) >= ofOneAccount) {
            throw new ApiProblemException(HttpStatus.TOO_MANY_REQUESTS, IMAGE_BUSY, "You're already uploading "
                    + ofOneAccount + " images. Wait for one to finish, then send the next.");
        }
        if (inAll >= places) {
            throw busy();
        }
        here.merge(account, 1, Integer::sum);
        inAll++;
    }

    private synchronized void leave(Object account) {
        here.computeIfPresent(account, (who, uploads) -> uploads == 1 ? null : uploads - 1);
        inAll--;
    }

    private boolean turnComes() {
        try {
            return turns.tryAcquire(patience.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static ApiProblemException busy() {
        return new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, IMAGE_BUSY,
                "Another image is being processed. Try again in a moment.");
    }

    /** How many uploads are here now, waiting or worked on. */
    synchronized int length() {
        return inAll;
    }
}
