package com.innbucks.bookingservice.idempotency;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;


@Component
public class InMemoryIdempotencyStore implements IdempotencyStore {

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Window, AtomicLong> charged = new ConcurrentHashMap<>();

    @Override
    public Optional<IdempotencyEntry> get(String key) {
        Entry entry = entries.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (entry.expiresAtEpochSeconds() <= Instant.now().getEpochSecond()) {
            entries.remove(key);
            return Optional.empty();
        }
        return Optional.of(entry.payload());
    }

    @Override
    public boolean tryReserve(String key, long ttlSeconds) {
        long now = Instant.now().getEpochSecond();
        Entry reservation = new Entry(new IdempotencyEntry.Reserved(), now + ttlSeconds);
        Entry existing = entries.compute(key, (k, current) -> {
            if (current == null || current.expiresAtEpochSeconds() <= now) {
                return reservation;
            }
            return current;
        });
        return existing == reservation;
    }

    @Override
    public void putMade(String key, String confirmationNumber, long ttlSeconds) {
        entries.put(key, new Entry(
                new IdempotencyEntry.Made(confirmationNumber),
                Instant.now().getEpochSecond() + ttlSeconds
        ));
    }

    @Override
    public void release(String key) {
        entries.remove(key);
    }

    @Override
    public boolean claimBudget(Budget budget, long bytes, long maxBytes, long windowSeconds) {
        long window = Instant.now().getEpochSecond() / windowSeconds;
        charged.keySet().removeIf(w -> w.budget() == budget && w.number() < window - 1);
        AtomicLong used = charged.computeIfAbsent(new Window(budget, window), w -> new AtomicLong());
        if (used.addAndGet(bytes) > maxBytes) {
            used.addAndGet(-bytes);
            return false;
        }
        return true;
    }

    private record Entry(IdempotencyEntry payload, long expiresAtEpochSeconds) {
    }

    private record Window(Budget budget, long number) {
    }
}
