package com.innbucks.bookingservice.repository;

import com.innbucks.bookingservice.entity.Booking;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BookingRepository extends JpaRepository<Booking, UUID> {

    /**
     * One page of the bookings made in the app on the caller's proven phone
     * ({@code security/Buyer}), newest first. Never by the email alone: it is
     * typed, and nothing says it is the caller's.
     */
    List<Booking> findByPhoneNumberAndUserEmailInOrderByCreatedAtDescIdDesc(
            String phoneNumber, Collection<String> signInNames, Pageable page);

    Optional<Booking> findByConfirmationNumber(String confirmationNumber);

    List<Booking> findByEventId(UUID eventId);

    // Attendees to notify on an event change/cancel: only CONFIRMED bookings
    // (PENDING holds and CANCELLED bookings aren't ticket holders).
    List<Booking> findByEventIdAndStatus(UUID eventId, Booking.BookingStatus status);

    /**
     * The next active (PENDING or CONFIRMED) bookings of an event, by id: what
     * a cancelled event's job still has to cancel (TIC-58). Ids only; each is
     * then locked and re-checked in its own short transaction.
     */
    @Query(value = """
            SELECT id FROM bookings
            WHERE event_id = :eventId AND status IN ('PENDING', 'CONFIRMED')
            ORDER BY id
            LIMIT :limit
            """, nativeQuery = true)
    List<UUID> findActiveIdsByEvent(@Param("eventId") UUID eventId, @Param("limit") int limit);

    /**
     * Bookings of an event that hold or may still hold tickets: PENDING or
     * CONFIRMED, or CANCELLED with a payment that may still land and
     * resurrect it (H2). An event with any cannot be given a seating plan
     * (TIC-6, TIC-36): those tickets were sold without a place on the map.
     */
    @Query(value = "SELECT COUNT(*) FROM bookings WHERE event_id = :eventId AND (status IN ('PENDING', 'CONFIRMED') "
            + "OR (status = 'CANCELLED' AND payment_open_until > :now))", nativeQuery = true)
    long countActiveByEvent(@Param("eventId") UUID eventId, @Param("now") java.time.LocalDateTime now);

    // Phone-number lookup (most-recent first). One phone may have many
    // bookings across events / over time, so this returns a list rather than
    // an Optional, and always with a limit: there is no read of all of them.
    // See GET /bookings/phone/{phoneNumber} and GET /bookings/me/tickets.
    List<Booking> findByPhoneNumberAndStatusOrderByCreatedAtDescIdDesc(
            String phoneNumber, Booking.BookingStatus status, Limit limit);

    // The same lookup for an EVENT_ORGANIZER: only bookings of events they own
    // (tenantUserUuid is stamped from the event at booking time). A row with no
    // stamp never matches, so it fails closed for organizers.
    List<Booking> findByPhoneNumberAndTenantUserUuidAndStatusOrderByCreatedAtDescIdDesc(
            String phoneNumber, UUID tenantUserUuid, Booking.BookingStatus status, Limit limit);

    // POST /bookings, the per-number cap: bookings for this purchaser phone
    // created after `since` that are not `paid` (PENDING or CANCELLED). Uses
    // idx_bookings_phone_number; one phone has few rows.
    @Query("""
            SELECT COUNT(b) FROM Booking b
            WHERE b.phoneNumber = :phone AND b.status <> :paid AND b.createdAt > :since
            """)
    long countUnpaidSince(@Param("phone") String phone,
                          @Param("paid") Booking.BookingStatus paid,
                          @Param("since") LocalDateTime since);

    // The oldest of those, so the refusal can say when a place frees up.
    @Query("""
            SELECT MIN(b.createdAt) FROM Booking b
            WHERE b.phoneNumber = :phone AND b.status <> :paid AND b.createdAt > :since
            """)
    LocalDateTime oldestUnpaidSince(@Param("phone") String phone,
                                    @Param("paid") Booking.BookingStatus paid,
                                    @Param("since") LocalDateTime since);

    // POST /bookings/ticket-check: bookings of the event in `status` whose
    // ticket the phone holds, as the purchaser or as a named attendee with
    // their own phone. Both phones are stored in E.164.
    @Query("""
            SELECT COUNT(b) FROM Booking b
            WHERE b.eventId = :eventId AND b.status = :status
              AND (b.phoneNumber = :phone
                   OR EXISTS (SELECT i.id FROM BookingItem i
                              WHERE i.booking = b AND i.attendeePhone = :phone))
            """)
    long countHeldBy(@Param("eventId") UUID eventId,
                     @Param("phone") String phone,
                     @Param("status") Booking.BookingStatus status);

    // The booking row's write lock. Every path that changes a booking's stock
    // takes it FIRST, before any category row (StockLedger has the order):
    // confirm (and its resurrect phase), cancel, extend-hold and the write
    // phase of reverse. No fetch join and no
    // DISTINCT, because Postgres refuses FOR UPDATE with DISTINCT and on the
    // nullable side of an outer join, so findByIdWithItems cannot be locked.
    // The caller loads the items afterwards in the same transaction (one
    // query). Waits for a lock another transaction holds.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    Optional<Booking> lockById(@Param("id") UUID id);

    // The expiry sweep's variant: a row another transaction holds (a confirm,
    // a cancel, a reversal mid-write) is SKIPPED, not waited for, so the sweep
    // never queues behind a buyer. Empty when the row is locked or gone; the
    // next sweep picks it up if it is still due.
    @Query(value = "SELECT * FROM bookings WHERE id = :id FOR UPDATE SKIP LOCKED", nativeQuery = true)
    Optional<Booking> lockByIdSkipLocked(@Param("id") UUID id);

    // Sales agents (V36): a transaction-scoped advisory lock on one (agent,
    // event) pair, taken by an agent's sale FIRST in its claim transaction,
    // before any category_inventory row, so the agent's ticket cap is counted
    // exactly (BookingItemRepository.countActiveByAgentAndEvent): two sales of
    // one agent queue here. Released at commit or rollback. Nothing else takes
    // it, and a transaction takes at most one, so it adds no cycle to the lock
    // order (StockLedger). A key that two pairs share only makes them queue.
    // pg_advisory_xact_lock returns void; called in FROM, it always runs.
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(CAST(:namespace AS integer), CAST(:pairKey AS integer))",
            nativeQuery = true)
    Integer lockAgentSales(@Param("namespace") int namespace, @Param("pairKey") int pairKey);

    // A buyer's lock (TIC-53): transaction-scoped, one (phone, event) pair,
    // taken by an online booking of an event with a per-buyer limit right
    // after the seating lock and before any stock row, so the buyer's count
    // (BookingItemRepository.countActiveByPhoneAndEvent) and open booking are
    // read exactly. Box office and agent sales never take it, and a
    // transaction takes at most one, so it adds no cycle to the lock order.
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(CAST(:namespace AS integer), CAST(:pairKey AS integer))",
            nativeQuery = true)
    Integer lockBuyer(@Param("namespace") int namespace, @Param("pairKey") int pairKey);

    // The phone's unpaid booking for the event, if any (TIC-53): its hold's
    // end, the latest when there are several. A PENDING booking whose hold
    // lapsed with no payment open is about to be swept and is left out.
    @Query("""
            SELECT MAX(b.expiresAt) FROM Booking b
            WHERE b.phoneNumber = :phone AND b.eventId = :eventId
              AND b.status = :pending
              AND (b.expiresAt > :now OR b.paymentOpenUntil > :now)
            """)
    LocalDateTime findOpenBookingExpiry(@Param("phone") String phone, @Param("eventId") UUID eventId,
                                        @Param("pending") Booking.BookingStatus pending,
                                        @Param("now") LocalDateTime now);

    // The expiry sweep's candidates, read with NO lock: PENDING holds that
    // lapsed before :now, oldest first, (expires_at, id) as a keyset cursor so
    // a booking the sweep has to skip never stops it reaching the ones after
    // it. Served by idx_bookings_pending_expires_at (V9). First page here,
    // later pages from findExpiryCandidatesAfter.
    @Query("""
        SELECT new com.innbucks.bookingservice.repository.ExpiryCandidate(b.id, b.expiresAt)
        FROM Booking b
        WHERE b.status = com.innbucks.bookingservice.entity.Booking.BookingStatus.PENDING
          AND b.expiresAt < :now
        ORDER BY b.expiresAt, b.id
    """)
    List<ExpiryCandidate> findExpiryCandidates(@Param("now") LocalDateTime now, Limit limit);

    @Query("""
        SELECT new com.innbucks.bookingservice.repository.ExpiryCandidate(b.id, b.expiresAt)
        FROM Booking b
        WHERE b.status = com.innbucks.bookingservice.entity.Booking.BookingStatus.PENDING
          AND b.expiresAt < :now
          AND (b.expiresAt > :afterExpiresAt OR (b.expiresAt = :afterExpiresAt AND b.id > :afterId))
        ORDER BY b.expiresAt, b.id
    """)
    List<ExpiryCandidate> findExpiryCandidatesAfter(@Param("now") LocalDateTime now,
                                                    @Param("afterExpiresAt") LocalDateTime afterExpiresAt,
                                                    @Param("afterId") UUID afterId,
                                                    Limit limit);

    // The sweep's state change, as one bulk statement under the row lock the
    // sweep already holds. Native, so no entity callback runs: it stamps
    // updated_at itself (:now, bound from Java in UTC) and bumps version, so an
    // optimistic writer that read the row before (extend-hold) loses with a
    // 409 rather than writing PENDING back. Clears the persistence context so
    // the locked entity, still PENDING in memory, can never be flushed over it.
    // Records the reason (V25): an expired hold may be resurrected by a payment
    // that lands late.
    @Modifying(clearAutomatically = true)
    @Query(value = """
        UPDATE bookings
           SET status = 'CANCELLED', cancel_reason = 'EXPIRED', expires_at = NULL, updated_at = :now,
               version = version + 1
         WHERE id = :id AND status = 'PENDING'
    """, nativeQuery = true)
    int markExpired(@Param("id") UUID id, @Param("now") LocalDateTime now);

    // EventReminderScheduler scan: which events still have CONFIRMED bookings
    // that were never considered for the pre-event reminder. Bounded by the
    // partial index idx_bookings_reminder_pending (V18).
    @Query("""
            select distinct b.eventId from Booking b
            where b.status = com.innbucks.bookingservice.entity.Booking.BookingStatus.CONFIRMED
              and b.reminderSentAt is null
            """)
    List<UUID> findEventIdsWithUnremindedConfirmed();

    List<Booking> findByEventIdAndStatusAndReminderSentAtIsNull(
            UUID eventId, Booking.BookingStatus status);

    // Same scan for the T-2-DAYS reminder stage (SMS + email). Bounded by
    // idx_bookings_reminder2d_pending (V19).
    @Query("""
            select distinct b.eventId from Booking b
            where b.status = com.innbucks.bookingservice.entity.Booking.BookingStatus.CONFIRMED
              and b.reminder2dSentAt is null
            """)
    List<UUID> findEventIdsWithUn2dRemindedConfirmed();

    List<Booking> findByEventIdAndStatusAndReminder2dSentAtIsNull(
            UUID eventId, Booking.BookingStatus status);

    // OrganizerEventReminderScheduler scan: events with CONFIRMED bookings
    // whose organizer hasn't had the day-before headline email yet (no marker
    // row in organizer_event_reminders, V21).
    @Query("""
            select distinct b.eventId from Booking b
            where b.status = com.innbucks.bookingservice.entity.Booking.BookingStatus.CONFIRMED
              and b.eventId not in (
                  select r.eventId from OrganizerEventReminder r)
            """)
    List<UUID> findEventIdsForOrganizerReminder();

    long countByEventIdAndStatus(UUID eventId, Booking.BookingStatus status);

    // Tickets sold for one event = booking items of its CONFIRMED bookings.
    @Query("""
            select count(i) from Booking b join b.items i
            where b.eventId = :eventId
              and b.status = com.innbucks.bookingservice.entity.Booking.BookingStatus.CONFIRMED
            """)
    long countConfirmedTickets(@Param("eventId") UUID eventId);

    // Booking + items in one round trip. Booking.items is LAZY and
    // open-in-view is off, so every single-booking path that renders tickets
    // loads through here: the ticket delivery listener and the manual resend
    // (which read the items OUTSIDE any transaction — no connection is held
    // across the WhatsApp/email calls), the by-id views and the reverse's
    // read-only first phase. Not the locking writes: see lockById. DISTINCT
    // collapses the
    // fetch-join fan-out. Never add a fetch-joined collection to a PAGED
    // query: Hibernate would page in memory (HHH90003004).
    @Query("""
        SELECT DISTINCT b FROM Booking b
        LEFT JOIN FETCH b.items
        WHERE b.id = :id
    """)
    Optional<Booking> findByIdWithItems(@Param("id") UUID id);

    /**
     * A booking by its link token (V31), with its items: the buyer's public
     * page and the checkout's status poll. Same shape as
     * {@link #findByIdWithItems}.
     */
    @Query("""
        SELECT DISTINCT b FROM Booking b
        LEFT JOIN FETCH b.items
        WHERE b.linkToken = :token
    """)
    Optional<Booking> findByLinkTokenWithItems(@Param("token") String token);

    // Same, keyed by confirmation number: the owner lookup
    // (GET /bookings/confirmation/{n}) and the gate lookup both render the
    // booking's tickets.
    @Query("""
        SELECT DISTINCT b FROM Booking b
        LEFT JOIN FETCH b.items
        WHERE b.confirmationNumber = :confirmationNumber
    """)
    Optional<Booking> findByConfirmationNumberWithItems(@Param("confirmationNumber") String confirmationNumber);

    // --- promo codes (V27) ---

    /** Bookings that used the code and still count (not CANCELLED), for its max_uses. */
    long countByPromoCodeIdAndStatusNot(UUID promoCodeId, Booking.BookingStatus status);

    /** The same for one buyer, by phone, for max_uses_per_customer. */
    long countByPromoCodeIdAndPhoneNumberAndStatusNot(UUID promoCodeId, String phoneNumber,
                                                      Booking.BookingStatus status);

    /** The same by email, for a booking that carries no phone. */
    long countByPromoCodeIdAndUserEmailAndStatusNot(UUID promoCodeId, String userEmail,
                                                    Booking.BookingStatus status);

    /**
     * Uses and the discount given, per code AND currency (TIC-180), for the
     * organizer's list: a ZWG booking's discount is in ZWG and is never added
     * to a USD one. {@code currency} is NULL on rows made before V50 (the
     * cell's): the caller folds those into the cell currency.
     */
    @Query("""
        SELECT b.promoCodeId AS promoCodeId, b.currency AS currency, COUNT(b) AS uses,
               SUM(b.discountAmount) AS discountGiven
        FROM Booking b
        WHERE b.promoCodeId IN :promoCodeIds
          AND b.status <> :cancelledStatus
        GROUP BY b.promoCodeId, b.currency
    """)
    List<PromoCodeUsage> summarizePromoCodeUses(@Param("promoCodeIds") java.util.Collection<UUID> promoCodeIds,
                                                @Param("cancelledStatus") Booking.BookingStatus cancelledStatus);

    interface PromoCodeUsage {
        UUID getPromoCodeId();
        String getCurrency();
        Long getUses();
        java.math.BigDecimal getDiscountGiven();
    }

    // ---- Booking answers retention (V32) -------------------------------------------

    /** Events with bookings whose answers are due for deletion (answers_purge_after passed). */
    @Query(value = "SELECT DISTINCT event_id FROM bookings WHERE answers_purge_after < :now LIMIT :limit",
            nativeQuery = true)
    List<UUID> findEventIdsWithAnswersDue(@Param("now") LocalDateTime now, @Param("limit") int limit);

    @Modifying
    @Query(value = "UPDATE bookings SET answers_purge_after = NULL, answers_purged_at = :now "
            + "WHERE event_id = :eventId AND answers_purge_after IS NOT NULL", nativeQuery = true)
    int markAnswersPurged(@Param("eventId") UUID eventId, @Param("now") LocalDateTime now);

    /** The event moved: its bookings' answers are now due at {@code purgeAfter}. */
    @Modifying
    @Query(value = "UPDATE bookings SET answers_purge_after = :purgeAfter "
            + "WHERE event_id = :eventId AND answers_purge_after IS NOT NULL", nativeQuery = true)
    int rescheduleAnswersPurge(@Param("eventId") UUID eventId, @Param("purgeAfter") LocalDateTime purgeAfter);

    /** Whether any of the event's confirmed bookings had its answers deleted. */
    @Query("SELECT COUNT(b) > 0 FROM Booking b WHERE b.eventId = :eventId AND b.answersPurgedAt IS NOT NULL "
            + "AND b.status = com.innbucks.bookingservice.entity.Booking.BookingStatus.CONFIRMED")
    boolean anyAnswersPurged(@Param("eventId") UUID eventId);
}
