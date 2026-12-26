package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventCategory;
import com.innbucks.eventservice.scheduler.UnusedBannerCleanup;
import com.innbucks.eventservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Where a banner's bytes live (V37), against real Postgres: once in
 * event_banners whoever shows them, or still on the event that has held them
 * since before V37. Also what removes the unused ones, and the ways two of
 * these can meet.
 */
class EventBannerStoragePostgresIT extends PostgresIntegrationTestBase {

    private static final byte[] A = "banner A".getBytes(StandardCharsets.UTF_8);
    private static final byte[] B = "banner B".getBytes(StandardCharsets.UTF_8);

    @Autowired EventRepository events;
    @Autowired UnusedBannerCleanup cleanup;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    private final UUID organizer = UUID.randomUUID();

    @BeforeEach
    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM events WHERE tenant_user_uuid = ?", organizer);
        // Other classes' too: they delete their events and share this database.
        jdbc.update("DELETE FROM event_banners b WHERE NOT EXISTS"
                + " (SELECT 1 FROM events e WHERE e.banner_key = b.banner_key)");
    }

    private UUID event() {
        return events.save(Event.builder().tenantUserUuid(organizer).title("Jazz Night").venue("HICC")
                .country("Zimbabwe").category(EventCategory.CONCERT)
                .startDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(3))
                .endDateTime(LocalDateTime.now(ZoneOffset.UTC).plusDays(3).plusHours(2))
                .totalCapacity(100).availableTickets(100).active(true).deleted(false).build()).getEventId();
    }

    /** How an event has held its banner since before V37: its own copy of the bytes, no key. */
    private UUID eventHolding(byte[] bytes) {
        UUID id = event();
        jdbc.update("UPDATE events SET banner_image = ? WHERE event_id = ?", bytes, id);
        return id;
    }

    private UUID eventShowing(byte[] bytes) {
        UUID id = event();
        assertThat(events.writeBannerImage(id, bytes)).isEqualTo(1);
        return id;
    }

    private byte[] shownOn(UUID event) {
        return events.findBannerImage(event).orElse(null);
    }

    private byte[] heldBy(UUID event) {
        return jdbc.queryForObject("SELECT banner_image FROM events WHERE event_id = ?", byte[].class, event);
    }

    private String keyOf(UUID event) {
        return jdbc.queryForObject("SELECT banner_key FROM events WHERE event_id = ?", String.class, event);
    }

    private boolean stored(byte[] bytes) {
        int rows = jdbc.queryForObject("SELECT count(*) FROM event_banners WHERE bytes = ?", Integer.class, bytes);
        assertThat(rows).as("a picture is one row at most").isLessThanOrEqualTo(1);
        return rows == 1;
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    // ---- set, read, copy, clear ----------------------------------------------------

    @Test
    void theSamePictureOnTwoEvents_isStoredOnce() throws Exception {
        UUID first = eventShowing(A);
        UUID second = eventShowing(A);

        assertThat(shownOn(first)).isEqualTo(A);
        assertThat(shownOn(second)).isEqualTo(A);
        assertThat(stored(A)).isTrue();
        assertThat(keyOf(first)).isEqualTo(sha256(A)).isEqualTo(keyOf(second));
        assertThat(heldBy(first)).isNull();
        assertThat(events.findBannerHash(first)).contains(sha256(A));
        assertThat(shownOn(event())).as("an event with no banner").isNull();
    }

    @Test
    void anEventThatStillHoldsItsOwnBytes_showsThem_andComparesTheSame() throws Exception {
        UUID old = eventHolding(A);

        assertThat(shownOn(old)).isEqualTo(A);
        assertThat(events.findBannerHash(old)).contains(sha256(A));
        assertThat(stored(A)).as("nothing is moved by reading").isFalse();

        events.writeBannerImage(old, B);

        assertThat(shownOn(old)).isEqualTo(B);
        assertThat(heldBy(old)).isNull();
    }

    @Test
    void whatAnEventHoldsItself_isWhatItShows() {
        // An older pod still running during a rollout sets the old column only.
        UUID event = eventShowing(A);
        jdbc.update("UPDATE events SET banner_image = ? WHERE event_id = ?", B, event);

        assertThat(shownOn(event)).isEqualTo(B);
        assertThat(events.findBannerHash(event)).isEqualTo(events.findBannerHash(eventHolding(B)));
    }

    @Test
    void copying_namesTheStoredBanner_andMovesASourcesOwnBytesOnce() {
        UUID source = eventHolding(A);
        UUID first = event();
        UUID second = eventShowing(B);
        int version = jdbc.queryForObject("SELECT version FROM events WHERE event_id = ?", Integer.class, source);

        events.copyBannerImage(source, first);
        events.copyBannerImage(source, second);

        assertThat(List.of(source, first, second)).allSatisfy(event -> {
            assertThat(shownOn(event)).isEqualTo(A);
            assertThat(heldBy(event)).isNull();
        });
        assertThat(stored(A)).isTrue();
        assertThat(jdbc.queryForObject("SELECT version FROM events WHERE event_id = ?", Integer.class, source))
                .as("moving the bytes is no change to the event").isEqualTo(version);

        events.copyBannerImage(event(), second);
        assertThat(shownOn(second)).as("a source with no banner leaves none").isNull();
    }

    @Test
    void clearing_removesItWhicheverWayItIsHeld() {
        UUID named = eventShowing(A);
        UUID holding = eventHolding(A);

        events.clearBannerImage(named);
        events.clearBannerImage(holding);

        assertThat(shownOn(named)).isNull();
        assertThat(shownOn(holding)).isNull();
        assertThat(events.findBannerHash(named)).isEmpty();
    }

    // ---- the clean-up --------------------------------------------------------------

    @Test
    void aBannerGoesOnceNoEventShowsIt_andNotBefore() {
        UUID first = eventShowing(A);
        UUID second = eventShowing(A);
        events.writeBannerImage(first, B);

        cleanup.run();
        assertThat(stored(A)).as("the second event still shows it").isTrue();
        assertThat(shownOn(second)).isEqualTo(A);

        events.clearBannerImage(second);
        cleanup.run();
        assertThat(stored(A)).isFalse();
        assertThat(shownOn(first)).isEqualTo(B);
    }

    @Test
    void aDeletedEventsBannerGoes_unlessAnotherEventShowsIt() {
        UUID deleted = eventShowing(A);
        UUID alsoDeleted = eventShowing(B);
        UUID kept = eventShowing(B);
        jdbc.update("UPDATE events SET deleted = TRUE WHERE event_id IN (?, ?)", deleted, alsoDeleted);

        cleanup.run();

        assertThat(stored(A)).isFalse();
        assertThat(keyOf(deleted)).isNull();
        assertThat(shownOn(kept)).isEqualTo(B);
    }

    @Test
    void aRunTakesOnlyItsShare_oldestFirst() {
        events.clearBannerImage(eventShowing(A));
        jdbc.update("UPDATE event_banners SET created_at = created_at - INTERVAL '1 day' WHERE bytes = ?", A);
        events.clearBannerImage(eventShowing(B));

        assertThat(events.deleteUnusedBanners(1)).isEqualTo(1);

        assertThat(stored(A)).isFalse();
        assertThat(stored(B)).isTrue();
    }

    @Test
    void theDatabaseRefusesToRemoveABannerInUse() {
        UUID event = eventShowing(A);

        assertThatThrownBy(() -> jdbc.update("DELETE FROM event_banners WHERE bytes = ?", A))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(shownOn(event)).isEqualTo(A);
    }

    // ---- two at once ---------------------------------------------------------------

    @Test
    void aBannerBeingSetRightNow_isPassedOverByTheCleanUp() {
        events.clearBannerImage(eventShowing(A));
        UUID event = event();

        inTransaction(() -> {
            events.writeBannerImage(event, A);
            CompletableFuture.runAsync(cleanup::run).orTimeout(10, TimeUnit.SECONDS).join();
        });

        assertThat(shownOn(event)).isEqualTo(A);
    }

    @Test
    void aBannerSetWhileTheCleanUpRemovesIt_isStoredAgain() {
        events.clearBannerImage(eventShowing(A));
        UUID event = event();

        CompletableFuture<Integer> upload = inTransaction(() -> {
            assertThat(events.deleteUnusedBanners(100)).isPositive();
            return waiting(() -> events.writeBannerImage(event, A));
        });

        assertThat(upload.orTimeout(10, TimeUnit.SECONDS).join()).isEqualTo(1);
        assertThat(shownOn(event)).isEqualTo(A);
        assertThat(stored(A)).isTrue();
    }

    @Test
    void aBannerSetWhileItsEventIsBeingChanged_waitsAndLands() {
        UUID event = eventHolding(B);

        CompletableFuture<Integer> upload = inTransaction(() -> {
            jdbc.update("UPDATE events SET title = 'Jazz Night, moved' WHERE event_id = ?", event);
            return waiting(() -> events.writeBannerImage(event, A));
        });

        assertThat(upload.orTimeout(10, TimeUnit.SECONDS).join()).isEqualTo(1);
        assertThat(shownOn(event)).isEqualTo(A);
        assertThat(jdbc.queryForObject("SELECT title FROM events WHERE event_id = ?", String.class, event))
                .isEqualTo("Jazz Night, moved");
    }

    @Test
    void aSourceWhoseBannerChangesDuringTheCopy_keepsItsNewOne() {
        UUID source = eventHolding(A);
        UUID target = event();

        CompletableFuture<Integer> copy = inTransaction(() -> {
            events.writeBannerImage(source, B);
            return waiting(() -> events.copyBannerImage(source, target));
        });

        copy.orTimeout(10, TimeUnit.SECONDS).join();
        assertThat(shownOn(source)).as("the change is never undone by the copy").isEqualTo(B);
        assertThat(shownOn(target)).as("what the source showed when the copy began").isEqualTo(A);
    }

    // ---- going back to an older image ----------------------------------------------

    @Test
    void theRestoreScript_givesEveryEventItsOwnCopyAgain() throws Exception {
        UUID first = eventShowing(A);
        UUID second = eventShowing(A);
        UUID holding = eventHolding(B);
        UUID both = eventShowing(A);
        jdbc.update("UPDATE events SET banner_image = ? WHERE event_id = ?", B, both);
        UUID none = event();
        UUID deleted = eventShowing(A);
        jdbc.update("UPDATE events SET deleted = TRUE WHERE event_id = ?", deleted);
        String script = Files.readString(Path.of("..", "scripts", "restore-event-banners.sql"));

        for (int run = 1; run <= 2; run++) {
            jdbc.execute(script);

            assertThat(heldBy(first)).as("run %s", run).isEqualTo(A);
            assertThat(heldBy(second)).isEqualTo(A);
            assertThat(heldBy(holding)).isEqualTo(B);
            assertThat(heldBy(both)).as("what it held itself is newer").isEqualTo(B);
            assertThat(heldBy(none)).isNull();
            assertThat(heldBy(deleted)).isNull();
            assertThat(List.of(first, second, holding, both, none)).allSatisfy(e -> assertThat(keyOf(e)).isNull());
        }
        // And the newer image, back again, shows the same.
        assertThat(shownOn(first)).isEqualTo(A);
        cleanup.run();
        assertThat(stored(A)).isFalse();
        assertThat(shownOn(second)).isEqualTo(A);
    }

    // ---- helpers for the races -----------------------------------------------------

    private void inTransaction(Runnable work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> work.run());
    }

    private <T> T inTransaction(Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> work.get());
    }

    /** Starts the call on another connection and returns once Postgres has it waiting for a lock held here. */
    private <T> CompletableFuture<T> waiting(Supplier<T> call) {
        CompletableFuture<T> started = CompletableFuture.supplyAsync(call);
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (!somethingWaitsForALock()) {
            assertThat(started.isDone()).as("it was to wait for the lock").isFalse();
            assertThat(Instant.now()).as("still not waiting for the lock").isBefore(deadline);
        }
        return started;
    }

    /** Asked on a connection of its own: inside a transaction Postgres repeats the first answer. */
    private boolean somethingWaitsForALock() {
        return CompletableFuture.supplyAsync(() -> jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                               WHERE datname = current_database() AND wait_event_type = 'Lock')
                """, Boolean.class), CompletableFuture.delayedExecutor(20, TimeUnit.MILLISECONDS)).join();
    }
}
