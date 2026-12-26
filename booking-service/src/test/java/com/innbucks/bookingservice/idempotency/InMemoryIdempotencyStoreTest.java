package com.innbucks.bookingservice.idempotency;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class InMemoryIdempotencyStoreTest {

    @Test
    void putThenGet_returnsTheBooking() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();

        store.putMade("key", "INN-1", 60);

        assertEquals(Optional.of(new IdempotencyEntry.Made("INN-1")), store.get("key"));
    }

    @Test
    void get_returnsEmptyForUnknownKey() {
        assertTrue(new InMemoryIdempotencyStore().get("missing").isEmpty());
    }

    @Test
    void get_returnsEmptyAfterTtlExpires() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();
        store.putMade("key", "INN-1", 0);

        assertTrue(store.get("key").isEmpty());
        assertTrue(store.get("key").isEmpty());
    }

    @Test
    void tryReserve_succeedsOnEmptySlot_andBlocksDuplicate() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();

        assertTrue(store.tryReserve("key", 60));
        assertFalse(store.tryReserve("key", 60), "second reservation must lose");
    }

    @Test
    void tryReserve_get_returnsReserved() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();

        store.tryReserve("key", 60);

        Optional<IdempotencyEntry> result = store.get("key");
        assertTrue(result.isPresent());
        assertInstanceOf(IdempotencyEntry.Reserved.class, result.get());
    }

    @Test
    void putMade_replacesTheReservation() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();
        store.tryReserve("key", 60);

        store.putMade("key", "INN-1", 60);

        assertEquals(Optional.of(new IdempotencyEntry.Made("INN-1")), store.get("key"));
        assertFalse(store.tryReserve("key", 60));
    }

    @Test
    void release_freesReservation_andLetsNewReserveSucceed() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();
        store.tryReserve("key", 60);

        store.release("key");

        assertTrue(store.get("key").isEmpty());
        assertTrue(store.tryReserve("key", 60));
    }

    @Test
    void tryReserve_succeeds_afterExpiredReservation() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();
        store.tryReserve("key", 0); // already expired

        assertTrue(store.tryReserve("key", 60));
    }

    @Test
    void aBudget_fitsUpToTheCap_refusesWithoutKeepingTheCharge_andIsItsOwn() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();
        long window = 3600;

        assertTrue(store.claimBudget(IdempotencyStore.Budget.BRIEF, 600, 1000, window));
        assertFalse(store.claimBudget(IdempotencyStore.Budget.BRIEF, 500, 1000, window));
        // The refused 500 was taken back, so 400 still fits.
        assertTrue(store.claimBudget(IdempotencyStore.Budget.BRIEF, 400, 1000, window));
        assertFalse(store.claimBudget(IdempotencyStore.Budget.BRIEF, 1, 1000, window));
        assertTrue(store.claimBudget(IdempotencyStore.Budget.DAY, 1000, 1000, window));
    }
}
