package com.innbucks.userservice.testsupport;

import com.innbucks.userservice.entity.RefreshToken;
import com.innbucks.userservice.repository.RefreshTokenRepository;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Backs a mocked {@link RefreshTokenRepository} with a map keyed by token hash,
 * with the semantics of the real statements: the bulk revocations only touch
 * live rows, {@code markRotated} writes the two columns, and
 * {@code findRevokedAtById} reads what the "database" holds now. The account
 * locks are no-ops here; {@code RefreshRevocationRacePostgresIT} proves them on
 * Postgres.
 */
public final class InMemoryRefreshTokens {

    private InMemoryRefreshTokens() {
    }

    public static void backWith(RefreshTokenRepository repo, Map<String, RefreshToken> store) {
        when(repo.save(any(RefreshToken.class))).thenAnswer(inv -> {
            RefreshToken row = inv.getArgument(0);
            store.put(row.getTokenHash(), row);
            return row;
        });
        when(repo.findByTokenHash(any())).thenAnswer(inv ->
                Optional.ofNullable(store.get((String) inv.getArgument(0))));
        when(repo.findRevokedAtById(any(UUID.class))).thenAnswer(inv -> byId(store, inv.getArgument(0))
                .map(RefreshToken::getRevokedAt));
        when(repo.markRotated(any(UUID.class), any(Instant.class), any(UUID.class))).thenAnswer(inv -> {
            Optional<RefreshToken> row = byId(store, inv.getArgument(0));
            row.ifPresent(r -> {
                r.setRevokedAt(inv.getArgument(1));
                r.setReplacedById(inv.getArgument(2));
            });
            return row.isPresent() ? 1 : 0;
        });
        when(repo.revokeFamilyUnlocked(any(UUID.class), any(Instant.class))).thenAnswer(inv ->
                revokeWhere(store, r -> r.getFamilyId().equals(inv.getArgument(0)), inv.getArgument(1)));
        when(repo.revokeFamily(any(UUID.class), any(Instant.class))).thenAnswer(inv ->
                revokeWhere(store, r -> r.getFamilyId().equals(inv.getArgument(0)), inv.getArgument(1)));
        when(repo.revokeAllForUserUnlocked(any(Long.class), any(Instant.class))).thenAnswer(inv ->
                revokeWhere(store, r -> r.getUserId().equals(inv.getArgument(0)), inv.getArgument(1)));
        when(repo.revokeAllForUser(any(Long.class), any(Instant.class))).thenAnswer(inv ->
                revokeWhere(store, r -> r.getUserId().equals(inv.getArgument(0)), inv.getArgument(1)));
    }

    private static Optional<RefreshToken> byId(Map<String, RefreshToken> store, UUID id) {
        return store.values().stream().filter(r -> r.getId().equals(id)).findFirst();
    }

    private static int revokeWhere(Map<String, RefreshToken> store,
                                   java.util.function.Predicate<RefreshToken> which, Instant now) {
        int n = 0;
        for (RefreshToken row : store.values()) {
            if (which.test(row) && row.getRevokedAt() == null) {
                row.setRevokedAt(now);
                n++;
            }
        }
        return n;
    }
}
