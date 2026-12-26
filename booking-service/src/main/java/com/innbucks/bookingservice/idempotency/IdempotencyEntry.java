package com.innbucks.bookingservice.idempotency;

/** What the store knows about an Idempotency-Key. */
public sealed interface IdempotencyEntry {

    /** A request with the key is running: another one is told to wait (409). */
    record Reserved() implements IdempotencyEntry {}

    /** The key made this booking: a retry is answered from it. */
    record Made(String confirmationNumber) implements IdempotencyEntry {}

    /**
     * The whole answer, as it was kept until 2026-12-26. Read, never written:
     * the last of them ends a day after the first image that writes
     * {@link Made} is deployed, and this can go after that.
     */
    record Completed(StoredResponse response) implements IdempotencyEntry {}
}
