package com.innbucks.bookingservice.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "bookings")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    // Optimistic-lock token. Hibernate increments it on every UPDATE and
    // adds `... WHERE id = ? AND version = ?` to the generated SQL, so two
    // concurrent confirms can't both commit. The second one's UPDATE
    // touches 0 rows and throws OptimisticLockException — confirmBooking
    // surfaces that as a 409 Conflict ("booking already confirmed").
    @Version
    @Column(nullable = false)
    private Long version;

    @Column
    private String userEmail;

    // The PURCHASER's full name, captured at POST /bookings (body field, or
    // the JWT's firstName/lastName for an authenticated customer). This is
    // what turns the organizer's bookings view from a list of MSISDNs into a
    // guest list. Nullable only for rows that pre-date V22 — the create path
    // requires it. (V22)
    @Column(name = "customer_name")
    private String customerName;

    // Captured from the JWT's phoneNumber claim at booking time. Optional —
    // some JWTs (system users, older tokens) don't carry the claim, so the
    // booking is still valid without one. Indexed so `findByPhoneNumber*`
    // lookups don't full-scan.
    @Column
    private String phoneNumber;

    @Column(nullable = false)
    private UUID eventId;

    @Column(nullable = false, unique = true)
    private String confirmationNumber;

    /**
     * The key of this booking's public pages (V31): the buyer's page with
     * every ticket's QR, and the checkout's status poll. Random
     * ({@link com.innbucks.bookingservice.service.LinkTokens}), set at insert,
     * never changed. It goes to the buyer only: the create response, the
     * buyer's own list, and the links in what we send them. Never on a staff
     * view, a public view keyed by id, a log line or an S2S payload.
     */
    @Column(name = "link_token", nullable = false, unique = true, length = 32, updatable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private String linkToken;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private BookingStatus status;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal totalAmount;

    // The promo code this booking used (V27), as typed and as found: the id
    // counts its uses under the code's row lock, the text survives a later
    // change to the code. discountAmount is the whole booking's discount,
    // already taken off totalAmount. All three null when no code was used.
    @Column(name = "promo_code_id")
    private UUID promoCodeId;

    @Column(name = "promo_code", length = 40)
    private String promoCode;

    @Column(name = "discount_amount", precision = 10, scale = 2)
    private BigDecimal discountAmount;

    // Stable cross-service identifier of the owning organizer, mirrored
    // from events.tenant_user_uuid via EventLookupDTO at create time.
    // Powers the scan authorization: the organizer's organizerUuid JWT
    // claim (or, for a super-app scanner, the organizer event-service names
    // as the scanner's team) must equal this column for the ticket to
    // redeem. Null only when event-service was unreachable at create —
    // such a ticket refuses with WRONG_ORGANIZER at the gate.
    @Column(name = "tenant_user_uuid")
    private UUID tenantUserUuid;

    // Filled in at /confirm when the customer redeems points. Null on
    // pending or pure-cash confirmations.
    @Column(precision = 18, scale = 4)
    private BigDecimal pointsUsed;

    // The cash portion paid at /confirm. Defaults to totalAmount on a
    // pure-cash confirmation; reduced when points were used.
    @Column(precision = 10, scale = 2)
    private BigDecimal cashAmount;

    // LAZY, like every association in this service: open-in-view is off, so
    // a path that renders the tickets either reads them inside a transaction
    // (lists: one batched query, hibernate.default_batch_fetch_size) or
    // fetches them in its query (findByIdWithItems /
    // findByConfirmationNumberWithItems). EAGER made every booking query —
    // reminders, the event-change broadcast, the cancel listener, the gate
    // scan — pay one extra items query per booking whether it read them or not.
    // Excluded from Lombok's equals/hashCode/toString: they would initialise
    // the collection (or throw outside a session), and BookingItem points
    // straight back here, so the pair recursed.
    @OneToMany(mappedBy = "booking", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private List<BookingItem> items;

    /**
     * The tickets that take a seat or a place in the stock: every ticket but
     * an infant on a lap (TIC-75). What event-service's availability mirror
     * consumes and releases.
     */
    public int placeCount() {
        return items == null ? 0 : (int) items.stream().filter(BookingItem::takesPlace).count();
    }

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    // When a PENDING booking's seat-hold runs out. The expiration scheduler
    // flips such bookings to CANCELLED and releases the seats. Null for
    // CONFIRMED (paid — no hold) and for legacy bookings created before the
    // hold model existed.
    private LocalDateTime expiresAt;

    // The latest instant a payment for this booking may still land (V25).
    // extend-hold stamps it with the deadline payment-service asks for before
    // it mints each instrument, and never moves it earlier, so a value in the
    // future means "a payment may be live": the customer cancel refuses while
    // it holds (409 PAYMENT_IN_PROGRESS). NULL = no payment was ever started
    // (and every pre-V25 row), which is what lets an expired hold that nobody
    // tried to pay for be cancelled without a "cancelled" SMS. UTC.
    @Column(name = "payment_open_until")
    private LocalDateTime paymentOpenUntil;

    // The terms-and-conditions version the buyer accepted, and when (V32);
    // both null when the event had no terms. Never deleted: the consent record.
    // Written once, at insert: no later save of a stale entity can change
    // what the buyer accepted.
    @Column(name = "terms_version", updatable = false)
    private Integer termsVersion;

    @Column(name = "terms_accepted_at", updatable = false)
    private LocalDateTime termsAcceptedAt;

    // When this booking's answers are deleted (the event's end + 90 days),
    // and when they were. Null purge-after = nothing left to delete. See
    // BookingAnswersRetentionJob. UTC. Insert-only for JPA: the job changes
    // them with one UPDATE per event, and a stale entity saved later (a
    // reverse, an attendee edit) must not write the old values back.
    @Column(name = "answers_purge_after", updatable = false)
    private LocalDateTime answersPurgeAfter;

    @Column(name = "answers_purged_at", updatable = false)
    private LocalDateTime answersPurgedAt;

    // The add-ons' total (V33), already inside totalAmount; null when none.
    @Column(name = "add_ons_amount", precision = 10, scale = 2)
    private BigDecimal addOnsAmount;

    // The currency every amount on this booking is in (V50, TIC-180): the
    // cell's (USD) or ZWG, fixed when the tickets are held. Written on every
    // NEW booking; NULL on rows made before V50, which are in the cell's
    // currency (see currencyOr). Insert-only, like the other terms fixed at
    // the hold.
    @Column(name = "currency", length = 3, updatable = false)
    private String currency;

    // How a ZWG booking was priced (V50): OFFICIAL_RATE or OWN_PRICES, the
    // event's setting at the hold. NULL on a USD booking.
    @Column(name = "zwg_pricing", length = 20, updatable = false)
    private String zwgPricing;

    // The official rate a ZWG booking was priced at (ZWG per 1 USD) and
    // InnRewards' id for it (V50). NULL unless zwg_pricing is OFFICIAL_RATE.
    @Column(name = "fx_rate", precision = 19, scale = 6, updatable = false)
    private BigDecimal fxRate;

    @Column(name = "fx_rate_id", updatable = false)
    private UUID fxRateId;

    // Why a CANCELLED booking was cancelled (V25, CHECK chk_bookings_cancel_reason).
    // Decides whether a payment that lands afterwards may resurrect it — see
    // CancelReason. NULL on every row cancelled before V25 (never resurrected)
    // and on any booking that is not CANCELLED; a resurrection clears it.
    @Enumerated(EnumType.STRING)
    @Column(name = "cancel_reason", length = 20)
    private CancelReason cancelReason;

    // The payment rail that paid for this booking (V29), as payment-service
    // names it: INNBUCKS_CODE, ECOCASH or ZIMSWITCH_CARD. Sent with the
    // confirm and set once; see PaymentMethods for what the organizer sees.
    // A String, not an enum: a rail payment-service adds later must never make
    // a row unreadable here. NULL = not recorded (pre-V29 rows until the
    // backfill, and any confirm that did not say).
    @Column(name = "payment_rail", length = 32)
    private String paymentRail;

    // Box office (V35): the organizer account that took the cash for this
    // booking. NULL on every online booking; that, with payment_rail = CASH,
    // is what marks a cash sale. Stamped once, under the row lock, at the
    // sale's confirm.
    @Column(name = "sold_by_user_uuid")
    private UUID soldByUserUuid;

    @Column(name = "sold_by_name", length = 254)
    private String soldByName;

    // Sales agents (V36): the event-team row (event-service scanner_id) a
    // sales agent sold this booking under, and their commission percentage
    // for the event at that moment. Both written at insert, never changed:
    // the agent's ticket cap is counted from sold_by_agent_id under a per-
    // (agent, event) lock, and a later change by the organizer must never
    // restate a past sale. NULL on every other booking. For an agent's sale,
    // sold_by_user_uuid is the agent's account and sold_by_name the name the
    // organizer gave them.
    @Column(name = "sold_by_agent_id", updatable = false)
    private UUID soldByAgentId;

    @Column(name = "agent_commission_percent", precision = 5, scale = 2, updatable = false)
    private BigDecimal agentCommissionPercent;

    // totalAmount x agentCommissionPercent / 100, HALF_UP to the cent, stamped
    // when the booking is CONFIRMED (markConfirmed: a cash sale at once, an
    // online one at payment-service's confirm, a resurrect too). Reports count
    // it only on CONFIRMED bookings: a voided or cancelled sale earns nothing.
    @Column(name = "agent_commission_amount", precision = 12, scale = 2)
    private BigDecimal agentCommissionAmount;

    // A voided cash sale (V35, cancel_reason CASH_VOIDED): who, when and why.
    @Column(name = "voided_by_user_uuid")
    private UUID voidedByUserUuid;

    @Column(name = "voided_by_name", length = 254)
    private String voidedByName;

    @Column(name = "voided_at")
    private LocalDateTime voidedAt;

    @Column(name = "void_reason", length = 500)
    private String voidReason;

    // When the DAY-OF pre-event reminder was sent (or consumed) for this
    // CONFIRMED booking. Set on the reminder attempt — success or failure —
    // so the hourly EventReminderScheduler never retries into spam; also set
    // silently for bookings whose event already started. Null = not yet
    // considered. UTC, like every LocalDateTime here.
    private LocalDateTime reminderSentAt;

    // When the T-2-DAYS reminder stage (SMS + email) was sent or consumed —
    // same exactly-once semantics as reminderSentAt. Stamped silently when
    // the booking only entered the scan inside the day-of window, so a
    // late booker gets one reminder, not two back-to-back. (V19)
    @Column(name = "reminder2d_sent_at")
    private LocalDateTime reminder2dSentAt;

    // Idempotency guard for the event-service availability release. Set true
    // after a successful PATCH /events/{id}/availability/release as part of
    // reversing a CONFIRMED booking; the reverse handler short-circuits the
    // release call when this is already true so a retry never double-credits
    // the event's stored availableTickets.
    @Column(name = "availability_released", nullable = false)
    @Builder.Default
    private boolean availabilityReleased = false;

    /**
     * The booking's currency: its own, else (a row made before V50)
     * {@code cellCurrency}. Every amount on the booking is in it.
     */
    public String currencyOr(String cellCurrency) {
        if (currency != null && !currency.isBlank()) {
            return currency;
        }
        return cellCurrency == null || cellCurrency.isBlank() ? "USD"
                : cellCurrency.trim().toUpperCase(java.util.Locale.ROOT);
    }

    @PrePersist
    public void onCreate() {
        this.createdAt = LocalDateTime.now(ZoneOffset.UTC);
        if (this.linkToken == null) {
            this.linkToken = com.innbucks.bookingservice.service.LinkTokens.newToken();
        }
        if (this.status == null) {
            this.status = BookingStatus.PENDING;
        }
    }

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }

    public enum BookingStatus {
        PENDING,
        CONFIRMED,
        CANCELLED
    }

    /**
     * Why a booking was cancelled. The values are the V25 CHECK's; a new one
     * needs a migration that widens it. Whether a late payment may bring the
     * booking back is decided here, in one place.
     */
    public enum CancelReason {
        /** The expiry sweep cancelled a lapsed hold. */
        EXPIRED(true),
        /** The buyer (or a SUPER_ADMIN) cancelled a PENDING booking via {@code PATCH /bookings/{id}/cancel}. */
        CUSTOMER_CANCELLED(true),
        /** The buyer released an unpaid booking through the public release (P2-4). */
        BUYER_RELEASED(true),
        /** A SUPER_ADMIN reversed a CONFIRMED booking: the money is being returned, never resurrected. */
        ADMIN_REVERSED(false),
        /** The organizer voided a box office cash sale (V35): the cash went back over the counter. */
        CASH_VOIDED(false),
        /**
         * The event was cancelled (V37, TIC-58). A payment that lands afterwards
         * never brings the booking back: it is recorded as a refund owed.
         */
        ORGANIZER_CANCELLED(false),
        /** The event was postponed and the buyer asked for their money back in the refund window (V37). */
        POSTPONEMENT_REFUND(false);

        private final boolean resurrectable;

        CancelReason(boolean resurrectable) {
            this.resurrectable = resurrectable;
        }

        /**
         * True when a payment that confirms after this cancellation brings the
         * booking back (stock permitting) rather than leaving the buyer paid
         * with no ticket. A NULL reason (cancelled before V25) never does.
         */
        public boolean resurrectable() {
            return resurrectable;
        }
    }
}
