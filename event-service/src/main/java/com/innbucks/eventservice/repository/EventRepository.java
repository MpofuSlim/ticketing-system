package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventCategory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EventRepository extends JpaRepository<Event, UUID> {

    // Note on the CAST(:param AS <type>) wrapping:
    // when these parameters arrive as Java null, the PostgreSQL JDBC driver
    // can't infer a Java-side type. For strings the binding falls through to
    // `bytea` and Postgres rejects `lower(bytea)` ("function lower(bytea)
    // does not exist"); for other types the binding is `unknown` and Postgres
    // fails to plan with "could not determine data type of parameter $n".
    // Either way the IS NULL guard would short-circuit at runtime, but
    // Postgres type-checks the entire boolean tree at plan time so it never
    // gets there. Adding the cast forces a typed bind; the cast is a no-op
    // for non-null values, and `cast(null as timestamp/varchar)` is still
    // NULL so the IS NULL branch behaves identically.

    // Series (V24, TIC-70): `(e.seriesState IS NULL OR e.seriesState = 'READY')`
    // keeps a series' TEMPLATE and its dates still GENERATING out of every list
    // that shows unpublished events. The active-only lists need no such line:
    // neither is ever active (chk_events_series_unpublished). The review queue
    // keeps templates on purpose: a series is reviewed through its template.
    //
    // One card per series (TIC-72): the four PUBLIC lists (findAllActiveOnly,
    // findAllActiveOnlyByCategory, searchByKeyword, findPublicByCountry) keep
    // only a series' FIRST date that matches the list's own filters, through
    // `NOT EXISTS (an earlier date of the same series that also matches)`. A
    // one-off event has no series, so `d.seriesId = e.seriesId` is never true
    // for it and it is always kept. The subquery repeats the outer filters
    // exactly: change one, change the other (EventSeriesListsPostgresIT). No
    // two dates of a series share a start (uq_events_series_start), so exactly
    // one date per series survives, and that index serves the subquery.

    // Get all non-deleted events with optional date filter — paginated
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND (e.seriesState IS NULL OR e.seriesState = 'READY')
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
    """)
    Page<Event> findAllActive(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            Pageable pageable
    );

    // Get only events flagged active=true (and non-deleted, not yet ended, and
    // not admin-rejected) with optional filters — paginated. The
    // `e.endDateTime > :now` filter hides events whose end-time has already
    // passed even if the expiry scheduler hasn't run yet, so the read is always
    // correct regardless of scheduler timing. `e.rejected = false` keeps an
    // admin-rejected event out of the public listing (belt-and-suspenders on
    // top of active=false, which reject also sets).
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.endDateTime > :now
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
        AND (CAST(:country AS string) IS NULL OR LOWER(e.country) = LOWER(CAST(:country AS string)))
        AND NOT EXISTS (
            SELECT d.eventId FROM Event d
            WHERE d.seriesId = e.seriesId
            AND d.startDateTime < e.startDateTime
            AND d.deleted = false
            AND d.active = true
            AND d.rejected = false
            AND d.endDateTime > :now
            AND (CAST(:from AS timestamp) IS NULL OR d.startDateTime >= :from)
            AND (CAST(:to AS timestamp) IS NULL OR d.startDateTime <= :to)
            AND (CAST(:venue AS string) IS NULL OR LOWER(d.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
            AND (CAST(:country AS string) IS NULL OR LOWER(d.country) = LOWER(CAST(:country AS string)))
        )
    """)
    Page<Event> findAllActiveOnly(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            @Param("country") String country,
            @Param("now") LocalDateTime now,
            Pageable pageable
    );

    // Same as findAllActiveOnly but additionally filters by category. Split into
    // its own method (rather than an optional :category IS NULL guard) so the
    // enum bind is never null — a null enum param can't be type-inferred by the
    // Postgres planner ("could not determine data type of parameter"), the same
    // failure mode the :venue/:from CASTs guard against. Callers invoke this
    // only when a category filter is actually supplied.
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.endDateTime > :now
        AND e.category = :category
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
        AND (CAST(:country AS string) IS NULL OR LOWER(e.country) = LOWER(CAST(:country AS string)))
        AND NOT EXISTS (
            SELECT d.eventId FROM Event d
            WHERE d.seriesId = e.seriesId
            AND d.startDateTime < e.startDateTime
            AND d.deleted = false
            AND d.active = true
            AND d.rejected = false
            AND d.endDateTime > :now
            AND d.category = :category
            AND (CAST(:from AS timestamp) IS NULL OR d.startDateTime >= :from)
            AND (CAST(:to AS timestamp) IS NULL OR d.startDateTime <= :to)
            AND (CAST(:venue AS string) IS NULL OR LOWER(d.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
            AND (CAST(:country AS string) IS NULL OR LOWER(d.country) = LOWER(CAST(:country AS string)))
        )
    """)
    Page<Event> findAllActiveOnlyByCategory(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            @Param("country") String country,
            @Param("category") EventCategory category,
            @Param("now") LocalDateTime now,
            Pageable pageable
    );

    // Non-deleted events flagged active=false — the "inactive" listing
    // (GET /events/inactive). Unlike the active queries this does NOT apply the
    // endDateTime > :now filter (inactive intentionally includes events that
    // have already ended) and does NOT filter on rejected (rejected events are
    // active=false too, so they show up here for an admin to find and approve).
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND (e.seriesState IS NULL OR e.seriesState = 'READY')
        AND e.active = false
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
        AND (CAST(:country AS string) IS NULL OR LOWER(e.country) = LOWER(CAST(:country AS string)))
    """)
    Page<Event> findAllInactiveOnly(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            @Param("country") String country,
            Pageable pageable
    );

    // Category-filtered counterpart of findAllInactiveOnly. Separate method so
    // the enum bind is always non-null (see findAllActiveOnlyByCategory).
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND (e.seriesState IS NULL OR e.seriesState = 'READY')
        AND e.active = false
        AND e.category = :category
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
        AND (CAST(:country AS string) IS NULL OR LOWER(e.country) = LOWER(CAST(:country AS string)))
    """)
    Page<Event> findAllInactiveOnlyByCategory(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            @Param("country") String country,
            @Param("category") EventCategory category,
            Pageable pageable
    );

    // Only return event if it is not soft deleted
    Optional<Event> findByEventIdAndDeletedFalse(UUID eventId);

    // Paginated list of an organizer's own (non-deleted) events. Keyed on the
    // stable cross-service organizerUuid (was email-as-tenantId until the V6/V7
    // refactor; the tenant_id column was dropped in V8). Used by GET /events/my
    // so an EVENT_ORGANIZER only sees the events they created.
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND (e.seriesState IS NULL OR e.seriesState = 'READY')
        AND e.tenantUserUuid = :tenantUserUuid
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
    """)
    Page<Event> findByTenantUserUuid(
            @Param("tenantUserUuid") UUID tenantUserUuid,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            Pageable pageable
    );

    // findByTenantUserUuid narrowed to one SalesStatus (GET /events/my
    // ?salesStatus=), so a paged list filters across every page, not just the
    // one the portal holds. This is SalesStatus.of written in SQL and must stay
    // so: CANCELLED (V26; a cancelled event is never active), NOT_PUBLISHED, then ENDED (now >= end), then
    // SALES_PAUSED (V30: its own pause or its series'), then SALES_CLOSED (now >= sales end), then
    // NOT_YET_ON_SALE (now < sales start), else ON_SALE.
    // EventSalesWindowPostgresIT checks every status against the Java rule.
    // :status is the enum's name; :now is UTC, like every column.
    //
    // Keep it FLAT: one branch per status, each spelling out every condition
    // of the steps before it. Spring Data parses every @Query with its own
    // ANTLR grammar at startup, and the same rule written as nested brackets
    // (seven levels deep) allocated about 900 MiB doing so. That churn grew
    // the heap to its maximum and the pod was OOMKilled at 640Mi and at 768Mi
    // on production (2026-11-12). This shape parses in about 215 MiB, like any
    // other query here. RepositoryQueryParseCostTest fails the build on a
    // query that costs much more.
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND (e.seriesState IS NULL OR e.seriesState = 'READY')
        AND e.tenantUserUuid = :tenantUserUuid
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
        AND (
             (:status = 'CANCELLED' AND e.cancelledAt IS NOT NULL)
          OR (:status = 'NOT_PUBLISHED' AND e.cancelledAt IS NULL AND (e.active = false OR e.rejected = true))
          OR (:status = 'ENDED' AND e.active = true AND e.rejected = false AND e.endDateTime <= :now)
          OR (:status = 'SALES_PAUSED' AND e.active = true AND e.rejected = false AND e.endDateTime > :now
              AND (e.salesPausedAt IS NOT NULL OR e.seriesPausedAt IS NOT NULL))
          OR (:status = 'SALES_CLOSED' AND e.active = true AND e.rejected = false AND e.endDateTime > :now
              AND e.salesPausedAt IS NULL AND e.seriesPausedAt IS NULL
              AND e.salesEndAt IS NOT NULL AND e.salesEndAt <= :now)
          OR (:status = 'NOT_YET_ON_SALE' AND e.active = true AND e.rejected = false AND e.endDateTime > :now
              AND e.salesPausedAt IS NULL AND e.seriesPausedAt IS NULL
              AND (e.salesEndAt IS NULL OR e.salesEndAt > :now)
              AND e.salesStartAt IS NOT NULL AND e.salesStartAt > :now)
          OR (:status = 'ON_SALE' AND e.active = true AND e.rejected = false AND e.endDateTime > :now
              AND e.salesPausedAt IS NULL AND e.seriesPausedAt IS NULL
              AND (e.salesEndAt IS NULL OR e.salesEndAt > :now)
              AND (e.salesStartAt IS NULL OR e.salesStartAt <= :now))
        )
    """)
    Page<Event> findByTenantUserUuidAndSalesStatus(
            @Param("tenantUserUuid") UUID tenantUserUuid,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            @Param("status") String status,
            @Param("now") LocalDateTime now,
            Pageable pageable
    );

    // Same as findByTenantUserUuid but additionally filters active=true, hides
    // events whose endDateTime has passed (independent of the expiry scheduler
    // so the read is always correct), and excludes admin-rejected events. Used
    // so an EVENT_ORGANIZER hitting /events/active only sees their own bookable
    // events.
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.endDateTime > :now
        AND e.tenantUserUuid = :tenantUserUuid
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
        AND (CAST(:country AS string) IS NULL OR LOWER(e.country) = LOWER(CAST(:country AS string)))
    """)
    Page<Event> findByTenantUserUuidActiveOnly(
            @Param("tenantUserUuid") UUID tenantUserUuid,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            @Param("country") String country,
            @Param("now") LocalDateTime now,
            Pageable pageable
    );

    // Category-filtered counterpart of findByTenantUserUuidActiveOnly. Separate
    // method so the enum bind is always non-null (see findAllActiveOnlyByCategory).
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.endDateTime > :now
        AND e.tenantUserUuid = :tenantUserUuid
        AND e.category = :category
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
        AND (CAST(:country AS string) IS NULL OR LOWER(e.country) = LOWER(CAST(:country AS string)))
    """)
    Page<Event> findByTenantUserUuidActiveOnlyByCategory(
            @Param("tenantUserUuid") UUID tenantUserUuid,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            @Param("country") String country,
            @Param("category") EventCategory category,
            @Param("now") LocalDateTime now,
            Pageable pageable
    );

    // An organizer's own inactive (active=false) events. Counterpart of
    // findAllInactiveOnly scoped to a single organizer, used so an
    // EVENT_ORGANIZER hitting /events/inactive only sees their own. No
    // endDateTime/rejected filter — same rationale as findAllInactiveOnly.
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND (e.seriesState IS NULL OR e.seriesState = 'READY')
        AND e.active = false
        AND e.tenantUserUuid = :tenantUserUuid
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
        AND (CAST(:country AS string) IS NULL OR LOWER(e.country) = LOWER(CAST(:country AS string)))
    """)
    Page<Event> findByTenantUserUuidInactiveOnly(
            @Param("tenantUserUuid") UUID tenantUserUuid,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            @Param("country") String country,
            Pageable pageable
    );

    // Category-filtered counterpart of findByTenantUserUuidInactiveOnly.
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND (e.seriesState IS NULL OR e.seriesState = 'READY')
        AND e.active = false
        AND e.tenantUserUuid = :tenantUserUuid
        AND e.category = :category
        AND (CAST(:from AS timestamp) IS NULL OR e.startDateTime >= :from)
        AND (CAST(:to AS timestamp) IS NULL OR e.startDateTime <= :to)
        AND (CAST(:venue AS string) IS NULL OR LOWER(e.venue) LIKE LOWER(CONCAT('%', CAST(:venue AS string), '%')))
        AND (CAST(:country AS string) IS NULL OR LOWER(e.country) = LOWER(CAST(:country AS string)))
    """)
    Page<Event> findByTenantUserUuidInactiveOnlyByCategory(
            @Param("tenantUserUuid") UUID tenantUserUuid,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("venue") String venue,
            @Param("country") String country,
            @Param("category") EventCategory category,
            Pageable pageable
    );

    // Upcoming events in a country: non-deleted, tenant-active, not admin-rejected,
    // and starting at or after the supplied cutoff (usually "now"). Country match
    // is case-insensitive since it's free text carried over from the JWT claim.
    // Used by /events/by-country. One row per series (TIC-72), like the other
    // public lists.
    @Query("""
        SELECT e FROM Event e
        WHERE UPPER(e.country) = UPPER(CAST(:country AS string))
        AND e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.startDateTime >= :cutoff
        AND NOT EXISTS (
            SELECT d.eventId FROM Event d
            WHERE d.seriesId = e.seriesId
            AND d.startDateTime < e.startDateTime
            AND d.deleted = false
            AND d.active = true
            AND d.rejected = false
            AND d.startDateTime >= :cutoff
            AND UPPER(d.country) = UPPER(CAST(:country AS string))
        )
    """)
    Page<Event> findPublicByCountry(@Param("country") String country,
                                    @Param("cutoff") LocalDateTime cutoff,
                                    Pageable pageable);

    // How many dates each series has on sale or coming up (TIC-72): the
    // `seriesDateCount` on a public list card. The same dates the series date
    // picker lists (TIC-73): made, published, not rejected, not deleted, not
    // ended. A series with none is absent from the answer.
    @Query("""
        SELECT e.seriesId, COUNT(e) FROM Event e
        WHERE e.seriesId IN :seriesIds
        AND e.seriesState = 'READY'
        AND e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.endDateTime > :now
        GROUP BY e.seriesId
    """)
    List<Object[]> countUpcomingPublicSeriesDates(@Param("seriesIds") java.util.Collection<UUID> seriesIds,
                                                  @Param("now") LocalDateTime now);

    // Detects an already-created event by the same organizer with identical title,
    // venue, and scheduled dateTime. Used as a duplicate-create guard. The legacy
    // (tenant_id, title, venue, start_date_time) DB-level unique constraint was
    // dropped with the tenant_id column in V8, so this app-layer exists-check is
    // the dup guard for new rows.
    boolean existsByTenantUserUuidAndTitleAndVenueAndStartDateTimeAndDeletedFalse(
            UUID tenantUserUuid, String title, String venue, LocalDateTime startDateTime
    );

    // Whether an organizer id names an organizer with at least one event: what
    // InnBucks staff adding a gate scanner for an organizer must name, so no
    // team row is ever created under a mistyped or invented id.
    boolean existsByTenantUserUuidAndDeletedFalse(UUID tenantUserUuid);

    // Free-text search across title, description and venue. Case-insensitive
    // substring match — typing "H" matches every event with H anywhere in
    // those fields; typing "Harare" narrows to events whose title/description/
    // venue mentions Harare. Excludes soft-deleted, inactive, ended and
    // admin-rejected events so the public search bar only surfaces bookable
    // events.
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.endDateTime > :now
        AND (
            LOWER(e.title)       LIKE LOWER(CONCAT('%', CAST(:q AS string), '%'))
         OR LOWER(e.description) LIKE LOWER(CONCAT('%', CAST(:q AS string), '%'))
         OR LOWER(e.venue)       LIKE LOWER(CONCAT('%', CAST(:q AS string), '%'))
        )
        AND NOT EXISTS (
            SELECT d.eventId FROM Event d
            WHERE d.seriesId = e.seriesId
            AND d.startDateTime < e.startDateTime
            AND d.deleted = false
            AND d.active = true
            AND d.rejected = false
            AND d.endDateTime > :now
            AND (
                LOWER(d.title)       LIKE LOWER(CONCAT('%', CAST(:q AS string), '%'))
             OR LOWER(d.description) LIKE LOWER(CONCAT('%', CAST(:q AS string), '%'))
             OR LOWER(d.venue)       LIKE LOWER(CONCAT('%', CAST(:q AS string), '%'))
            )
        )
    """)
    Page<Event> searchByKeyword(@Param("q") String q,
                                @Param("now") LocalDateTime now,
                                Pageable pageable);

    // Bulk-expires events whose end time is before the given cutoff and are
    // still flagged active=true. Used by the nightly expiry scheduler — an
    // event stays active until it has actually ended (endDateTime), not when
    // it starts.
    @Modifying
    @Query("""
        UPDATE Event e
        SET e.active = false, e.updatedAt = :now
        WHERE e.deleted = false
        AND e.active = true
        AND e.endDateTime < :cutoff
    """)
    int deactivateExpiredEvents(@Param("cutoff") LocalDateTime cutoff,
                                @Param("now") LocalDateTime now);

    // Atomically decrements availableTickets without ever going below zero.
    // Returns the number of rows updated (1 on success, 0 if the event is
    // missing/deleted or the requested count would underflow). Atomic at the
    // SQL level so concurrent confirms can't race past zero.
    @Modifying
    @Query("""
        UPDATE Event e
        SET e.availableTickets = e.availableTickets - :count
        WHERE e.eventId = :eventId
          AND e.deleted = false
          AND e.availableTickets >= :count
    """)
    int decrementAvailableTickets(@Param("eventId") UUID eventId, @Param("count") int count);

    // Atomically restores availableTickets when a confirmed booking is
    // reversed (admin refund, no-show, real-payment failure compensation).
    // Clamped to totalCapacity so a buggy caller / replay can never push
    // available above the event's seat count. Returns the number of rows
    // updated (1 on success, 0 if the event is missing/deleted or the
    // requested count would overflow totalCapacity).
    @Modifying
    @Query("""
        UPDATE Event e
        SET e.availableTickets = e.availableTickets + :count
        WHERE e.eventId = :eventId
          AND e.deleted = false
          AND e.availableTickets + :count <= e.totalCapacity
    """)
    int releaseAvailableTickets(@Param("eventId") UUID eventId, @Param("count") int count);

    // Events whose END has fallen inside [from, to). Internal: booking-service
    // asks this to decide which events to bill commission on, now that an
    // organizer is invoiced AFTER the event has run rather than in the month
    // the tickets happened to sell.
    //
    // Read LIVE, never denormalised onto the booking: a postponed event has its
    // endDateTime edited, and the whole point is that it bills in the period it
    // ACTUALLY ended in. A copy taken at booking time would bill the original
    // date and be wrong for exactly the events most likely to move.
    //
    // Half-open on purpose, matching the aggregation window it feeds: an event
    // ending at midnight belongs to the period that is starting, and is counted
    // once across two adjacent calls rather than twice or never.
    //
    // Soft-deleted events are excluded — a deleted event has no bookings worth
    // billing and would otherwise resurrect as an invoice line.
    @Query("""
        SELECT e.eventId FROM Event e
        WHERE e.deleted = false
          AND (e.seriesState IS NULL OR e.seriesState = 'READY')
          AND e.endDateTime >= :from
          AND e.endDateTime < :to
    """)
    List<UUID> findEventIdsEndedBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    // ---- Banners ------------------------------------------------------------------
    //
    // A banner's bytes are one row of event_banners, keyed by their SHA-256, and
    // an event names them in events.banner_key (V37). An event whose banner has
    // not been set or copied since V37 still holds its own bytes in
    // events.banner_image, and a non-null banner_image is always what the event
    // shows. Neither column is mapped on Event (see the note there), so these
    // queries are the only way to read or write a banner. Native, because JPQL
    // can only name mapped fields. None touches version or updated_at: callers
    // change the mapped bannerContentType / updatedAt through the entity in the
    // same transaction, which is what versions the banner URL.
    //
    // @Transactional joins the caller's transaction (every service path has one)
    // and gives a test fixture calling these directly one of its own.
    // flushAutomatically: on the create path the event's INSERT is still pending
    // in the persistence context, and these must run after it. Not
    // clearAutomatically: that would detach the Event the caller goes on to save.
    // Storing says DO UPDATE and not DO NOTHING: that locks the row already
    // there, so the clean-up cannot take it before the event names it.

    @Query(value = """
        SELECT COALESCE(e.banner_image, b.bytes) FROM events e
        LEFT JOIN event_banners b ON b.banner_key = e.banner_key
        WHERE e.event_id = :eventId
    """, nativeQuery = true)
    Optional<byte[]> findBannerImage(@Param("eventId") UUID eventId);

    /** Sets an event's banner. Its bytes are stored once, whoever else shows the same picture. */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(value = """
        WITH stored AS (
            INSERT INTO event_banners (banner_key, bytes)
            SELECT encode(sha256(upload.bytes), 'hex'), upload.bytes
            FROM (SELECT CAST(:bytes AS bytea) AS bytes) upload
            ON CONFLICT (banner_key) DO UPDATE SET banner_key = EXCLUDED.banner_key
            RETURNING banner_key)
        UPDATE events SET banner_image = NULL, banner_key = stored.banner_key
        FROM stored WHERE event_id = :eventId
    """, nativeQuery = true)
    int writeBannerImage(@Param("eventId") UUID eventId, @Param("bytes") byte[] bytes);

    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(value = "UPDATE events SET banner_image = NULL, banner_key = NULL WHERE event_id = :eventId",
            nativeQuery = true)
    int clearBannerImage(@Param("eventId") UUID eventId);

    /**
     * Shows one event's banner on another: its key, never a second copy. A
     * source still holding its own bytes hands them to event_banners first,
     * unless its banner was changed while this waited for its row.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(value = """
        WITH stored AS (
            INSERT INTO event_banners (banner_key, bytes)
            SELECT encode(sha256(banner_image), 'hex'), banner_image FROM events
            WHERE event_id = :sourceId AND banner_image IS NOT NULL
            ON CONFLICT (banner_key) DO UPDATE SET banner_key = EXCLUDED.banner_key
            RETURNING banner_key)
        UPDATE events SET banner_image = NULL, banner_key = COALESCE(
            (SELECT stored.banner_key FROM stored),
            (SELECT source.banner_key FROM events source WHERE source.event_id = :sourceId))
        WHERE event_id = :targetId OR (event_id = :sourceId AND banner_image IS NOT NULL)
    """, nativeQuery = true)
    int copyBannerImage(@Param("sourceId") UUID sourceId, @Param("targetId") UUID targetId);

    /**
     * What an event's banner is, wherever its bytes are: their SHA-256, empty
     * when it has none. Postgres hashes the bytes an event still holds, so a
     * 10 MB banner never crosses the wire to compare.
     */
    @Query(value = "SELECT COALESCE(encode(sha256(banner_image), 'hex'), banner_key) FROM events "
            + "WHERE event_id = :eventId", nativeQuery = true)
    Optional<String> findBannerHash(@Param("eventId") UUID eventId);

    /**
     * The series' dates that have not started (made or being made, not
     * deleted) whose banner is exactly the given one ({@link #findBannerHash}):
     * a null hash finds the dates with no banner. These are the dates still
     * showing the series' banner; any other date was given its own. Same dates
     * as {@link #findFutureSeriesDates}, narrowed by the hash.
     */
    @Query(value = """
        SELECT event_id FROM events
        WHERE series_id = :seriesId
        AND series_state IN ('GENERATING', 'READY')
        AND deleted = false
        AND cancelled_at IS NULL
        AND start_date_time > :now
        AND COALESCE(encode(sha256(banner_image), 'hex'), banner_key) IS NOT DISTINCT FROM CAST(:hash AS text)
    """, nativeQuery = true)
    List<UUID> findFutureSeriesDatesWithBanner(@Param("seriesId") UUID seriesId,
                                              @Param("now") LocalDateTime now,
                                              @Param("hash") String hash);

    /**
     * Removes stored banners that no event names any more, at most {@code
     * limit}; a deleted event names none. Safe on several replicas at once: a
     * banner being set right now is locked, so it is passed over, and the
     * foreign key refuses to remove one that was named meanwhile.
     */
    @Transactional
    default int deleteUnusedBanners(int limit) {
        forgetBannersOfDeletedEvents();
        return deleteBannersNobodyNames(limit);
    }

    /** First step of {@link #deleteUnusedBanners}; nothing else calls it. */
    @Transactional
    @Modifying
    @Query(value = "UPDATE events SET banner_key = NULL WHERE deleted AND banner_key IS NOT NULL",
            nativeQuery = true)
    int forgetBannersOfDeletedEvents();

    /** Second step of {@link #deleteUnusedBanners}; nothing else calls it. The batch is picked once (ARRAY). */
    @Transactional
    @Modifying
    @Query(value = """
        DELETE FROM event_banners WHERE banner_key = ANY (ARRAY(
            SELECT b.banner_key FROM event_banners b
            WHERE NOT EXISTS (SELECT 1 FROM events e WHERE e.banner_key = b.banner_key)
            ORDER BY b.created_at LIMIT :limit FOR UPDATE SKIP LOCKED))
    """, nativeQuery = true)
    int deleteBannersNobodyNames(@Param("limit") int limit);

    /**
     * The staff review queue (V17): events awaiting a decision, oldest
     * submission first. Same predicate as {@code idx_events_awaiting_review}.
     */
    @Query("""
        SELECT e FROM Event e
        WHERE e.deleted = false
        AND e.rejected = false
        AND e.approvedAt IS NULL
        AND e.submittedAt IS NOT NULL
        ORDER BY e.submittedAt ASC, e.eventId ASC
    """)
    Page<Event> findAwaitingReview(Pageable pageable);

    /**
     * Published events of these organizers that have not ended (deleted and
     * rejected ones excluded): what user-service asks before it suspends a
     * business's ticketing, which is refused while any is on sale.
     */
    @Query("""
        SELECT COUNT(e) FROM Event e
        WHERE e.tenantUserUuid IN :organizers
        AND e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.endDateTime > :now
    """)
    long countLiveByOrganizers(@Param("organizers") java.util.Collection<java.util.UUID> organizers,
                               @Param("now") LocalDateTime now);

    // ---- Series (V24, TIC-70) -------------------------------------------------

    /**
     * Every date a series has made, deleted ones included, never the template
     * (TIC-72 reports: a date's bookings stay its series' after the date is
     * skipped or removed). A date a schedule change detached has left the
     * series (series_id cleared), so it is not listed.
     */
    @Query("""
        SELECT e.id FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState <> 'TEMPLATE'
    """)
    List<UUID> findSeriesDateIds(@Param("seriesId") UUID seriesId);

    /**
     * The starts a series has made dates for from {@code from} on, deleted
     * dates included, so the generator never makes a start twice (the unique
     * index uq_events_series_start is the backstop).
     */
    @Query("""
        SELECT e.startDateTime FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState <> 'TEMPLATE'
        AND e.startDateTime >= :from
    """)
    List<LocalDateTime> findSeriesStartsFrom(@Param("seriesId") UUID seriesId, @Param("from") LocalDateTime from);

    /**
     * The schedule starts that a series' postponed or cancelled dates were made
     * for (TIC-125), from {@code from} on: made too, so the generator never
     * fills a start a date moved away from.
     */
    @Query("""
        SELECT e.seriesSlotStart FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesSlotStart IS NOT NULL
        AND e.seriesSlotStart >= :from
    """)
    List<LocalDateTime> findSeriesSlotStartsFrom(@Param("seriesId") UUID seriesId,
                                                 @Param("from") LocalDateTime from);

    /** Whether one of the series' dates was made for this start and has since moved away (TIC-125). */
    boolean existsBySeriesIdAndSeriesSlotStart(UUID seriesId, LocalDateTime seriesSlotStart);

    /**
     * Whether another date of the series (made or being made, deleted ones
     * included: uq_events_series_start covers them) already starts at this
     * time. Postponing a series date onto it is refused (TIC-125).
     */
    @Query("""
        SELECT COUNT(e) > 0 FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState IN ('GENERATING', 'READY')
        AND e.startDateTime = :start
        AND e.eventId <> :eventId
    """)
    boolean seriesStartTakenByAnother(@Param("seriesId") UUID seriesId, @Param("start") LocalDateTime start,
                                      @Param("eventId") UUID eventId);

    /** Whether a series already has a date (made or being made, deleted or not) starting then. */
    boolean existsBySeriesIdAndStartDateTimeAndSeriesStateIn(UUID seriesId, LocalDateTime startDateTime,
                                                             java.util.Collection<String> seriesStates);

    /** How many of a series' dates are in one state and not deleted. */
    long countBySeriesIdAndSeriesStateAndDeletedFalse(UUID seriesId, String seriesState);

    /** A series' dates from {@code from} on that are not deleted: what its cap counts. */
    @Query("""
        SELECT COUNT(e) FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState <> 'TEMPLATE'
        AND e.deleted = false
        AND e.startDateTime >= :from
    """)
    long countSeriesDatesFrom(@Param("seriesId") UUID seriesId, @Param("from") LocalDateTime from);

    /** The latest start a series has made a date for, deleted dates included; null when none. */
    @Query("""
        SELECT MAX(e.startDateTime) FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState <> 'TEMPLATE'
    """)
    LocalDateTime findLastSeriesStart(@Param("seriesId") UUID seriesId);

    /** Dates the generator started and has not finished, soonest first. */
    @Query("""
        SELECT e.eventId FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState = 'GENERATING'
        AND e.deleted = false
        ORDER BY e.startDateTime ASC, e.eventId ASC
    """)
    List<UUID> findGeneratingDateIds(@Param("seriesId") UUID seriesId, Pageable limit);

    /** A series' finished dates that have not ended, soonest first. */
    @Query("""
        SELECT e FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState = 'READY'
        AND e.deleted = false
        AND e.endDateTime > :now
        ORDER BY e.startDateTime ASC, e.eventId ASC
    """)
    Page<Event> findUpcomingSeriesDates(@Param("seriesId") UUID seriesId, @Param("now") LocalDateTime now,
                                        Pageable pageable);

    // ---- Dates for buyers (TIC-73) ----------------------------------------------

    /**
     * A series' dates a buyer may see that start in {@code [from, to)} and have
     * not ended: made, published, not rejected, not deleted. Soonest first.
     * Keep the WHERE in step with {@link #findPublicSeriesStarts}.
     */
    @Query("""
        SELECT e FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState = 'READY'
        AND e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.endDateTime > :now
        AND e.startDateTime >= :from
        AND e.startDateTime < :to
        ORDER BY e.startDateTime ASC, e.eventId ASC
    """)
    List<Event> findPublicSeriesDates(@Param("seriesId") UUID seriesId, @Param("from") LocalDateTime from,
                                      @Param("to") LocalDateTime to, @Param("now") LocalDateTime now,
                                      Pageable limit);

    /** The starts of every date {@link #findPublicSeriesDates} could list, from now on. Soonest first. */
    @Query("""
        SELECT e.startDateTime FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState = 'READY'
        AND e.deleted = false
        AND e.active = true
        AND e.rejected = false
        AND e.endDateTime > :now
        ORDER BY e.startDateTime ASC
    """)
    List<LocalDateTime> findPublicSeriesStarts(@Param("seriesId") UUID seriesId, @Param("now") LocalDateTime now,
                                               Pageable limit);

    // ---- Editing a series (TIC-71) ---------------------------------------------

    /**
     * A series' dates that have not started, made or being made, not deleted,
     * not cancelled, soonest first: what an edit of "every future date"
     * changes. A cancelled date (TIC-125) is never changed by the series again.
     */
    @Query("""
        SELECT e FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState IN ('GENERATING', 'READY')
        AND e.deleted = false
        AND e.cancelledAt IS NULL
        AND e.startDateTime > :now
        ORDER BY e.startDateTime ASC, e.eventId ASC
    """)
    List<Event> findFutureSeriesDates(@Param("seriesId") UUID seriesId, @Param("now") LocalDateTime now);

    /**
     * A series' dates that have not ended (TIC-72), made or still being made,
     * soonest first: what putting a team member on a whole series reaches.
     * Never the template.
     */
    @Query("""
        SELECT e FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState IN ('GENERATING', 'READY')
        AND e.deleted = false
        AND e.cancelledAt IS NULL
        AND e.endDateTime > :now
        ORDER BY e.startDateTime ASC, e.eventId ASC
    """)
    List<Event> findUnendedSeriesDates(@Param("seriesId") UUID seriesId, @Param("now") LocalDateTime now);

    /**
     * The same with deleted dates too: a move takes a deleted date along, so
     * it keeps blocking its start and the generator never makes it again.
     */
    @Query("""
        SELECT e FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState IN ('GENERATING', 'READY')
        AND e.startDateTime > :now
        ORDER BY e.startDateTime ASC, e.eventId ASC
    """)
    List<Event> findFutureSeriesDatesWithDeleted(@Param("seriesId") UUID seriesId, @Param("now") LocalDateTime now);

    /** A series' dates that have not ended and whose sales the series has not paused: what a pause closes. */
    @Query("""
        SELECT e FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesState IN ('GENERATING', 'READY')
        AND e.deleted = false
        AND e.cancelledAt IS NULL
        AND e.endDateTime > :now
        AND e.seriesPausedAt IS NULL
        ORDER BY e.startDateTime ASC, e.eventId ASC
    """)
    List<Event> findSeriesDatesToPause(@Param("seriesId") UUID seriesId, @Param("now") LocalDateTime now);

    /** A series' dates whose sales the series paused: what a resume puts back. */
    @Query("""
        SELECT e FROM Event e
        WHERE e.seriesId = :seriesId
        AND e.seriesPausedAt IS NOT NULL
        AND e.deleted = false
        ORDER BY e.startDateTime ASC, e.eventId ASC
    """)
    List<Event> findSeriesPausedDates(@Param("seriesId") UUID seriesId);

    /**
     * Events cancelled at or after {@code since} (V26, TIC-58), oldest first:
     * booking-service's catch-up read. Deleted ones included, though a
     * cancelled event cannot be deleted: its buyers are owed refunds.
     */
    @Query("""
        SELECT e FROM Event e
        WHERE e.cancelledAt IS NOT NULL
        AND e.cancelledAt >= :since
        ORDER BY e.cancelledAt ASC, e.eventId ASC
    """)
    List<Event> findCancelledSince(@Param("since") LocalDateTime since, Pageable pageable);

    /**
     * The next page after {@code (since, afterId)} in the same order (TIC-125):
     * many events cancelled at one instant (the rest of a series) page through
     * without repeating or skipping one.
     */
    @Query("""
        SELECT e FROM Event e
        WHERE e.cancelledAt IS NOT NULL
        AND (e.cancelledAt > :since OR (e.cancelledAt = :since AND e.eventId > :afterId))
        ORDER BY e.cancelledAt ASC, e.eventId ASC
    """)
    List<Event> findCancelledAfter(@Param("since") LocalDateTime since, @Param("afterId") UUID afterId,
                                   Pageable pageable);

    /** A date locked for the generator's last step, so two runs cannot both finish it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM Event e WHERE e.eventId = :eventId")
    Optional<Event> lockById(@Param("eventId") UUID eventId);
}
