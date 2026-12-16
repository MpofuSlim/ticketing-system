package innbucks.paymentservice.entity;

import innbucks.paymentservice.order.OrderType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Local ledger row for an InnBucks/veengu-backed ticketing payment. ONE row
 * per attempted payment — inserted PENDING before the call to
 * innbucks-core-gateway, then UPDATEd to SUCCEEDED or FAILED based on the
 * veengu verdict. The two writes happen in separate transactions
 * (Propagation.REQUIRES_NEW on PaymentRecordService methods) so a successful
 * veengu debit followed by a local DB blip leaves a PENDING row in the
 * ledger for reconciliation to investigate, rather than the row vanishing
 * silently.
 *
 * <p>Deliberately separate from the existing {@link Transaction} table:
 * {@code transactions} is the customer-initiated wallet transfer / withdrawal
 * ledger (different semantics, different velocity caps, different state
 * machine on top in {@code TransactionService}). {@code payment} is the
 * checkout-time debit for a booking — narrower domain, simpler shape.
 *
 * <p>Conventions mirror {@link Transaction}:
 * <ul>
 *   <li>Client-assigned UUID id (so we can log it before commit).</li>
 *   <li>{@code Instant} timestamps (always UTC; aligns with TIMESTAMPTZ).</li>
 *   <li>{@code @Enumerated(STRING)} for the status enum.</li>
 *   <li>{@code created_at} not updatable; {@code completed_at} set on the
 *       terminal transition.</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "payment")
// An UPDATE writes only the columns that changed. Without it every save wrote
// every column, so an informational write (a status-check stamp, a recorded
// reference) made from a copy read before a concurrent status change wrote the
// OLD status back over the new one. Status changes themselves are serialised by
// the row lock in PaymentRecordService.transitionFrom.
@org.hibernate.annotations.DynamicUpdate
public class Payment {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /**
     * Caller-assigned reference passed to veengu as its {@code reference}
     * field — the idempotency key on the upstream side. We generate it
     * locally with a {@code TKT-PMT-<uuid>} prefix so support can spot
     * ticketing rows in veengu's logs at a glance.
     */
    @Column(name = "payment_reference", nullable = false, unique = true, length = 64)
    private String paymentReference;

    /**
     * Which product this payment collects money for. Selects the
     * {@code OrderGateway} the reconciler/resolution paths confirm through.
     * Defaults to BOOKING (every pre-V12 row is one).
     */
    @Column(name = "order_type", nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    private OrderType orderType;

    /**
     * The product-side order reference — the ledger's order identity since
     * V12 (one active payment per (order_type, order_ref), enforced by the
     * {@code uq_payment_active_order} partial index). BOOKING rows carry the
     * booking UUID in canonical text form; MARKETPLACE rows the opaque
     * {@code MKT-...} ref.
     */
    @Column(name = "order_ref", nullable = false, length = 64)
    private String orderRef;

    /**
     * Legacy identity column: still populated for BOOKING rows (response
     * echo / back-compat, {@code idx_payment_booking} lookups) but NULL for
     * every other product since V12.
     */
    @Column(name = "booking_id")
    private UUID bookingId;

    @Column(name = "customer_msisdn", nullable = false, length = 32)
    private String customerMsisdn;

    /**
     * Direct-debit-era columns (nullable since V6): the 2D-code flow has no
     * wallet lookup and no destination account — the merchant identity is
     * implicit in the API credentials, and the customer approves the code
     * from their own app. Kept for historical rows.
     */
    @Column(name = "customer_account", length = 64)
    private String customerAccount;

    @Column(name = "merchant_account", length = 64)
    private String merchantAccount;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 8)
    private String currency;

    @Column(name = "status", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    private PaymentStatus status;

    /**
     * Which collection rail this row runs on (V13). Selects the client the
     * reconciler polls with and the artifact set the FE renders (code + QR
     * vs card checkout widget). Defaults to INNBUCKS_CODE — every pre-V13
     * row is a 2D-code payment.
     */
    @Column(name = "payment_rail", nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    private PaymentRail paymentRail;

    /** Veengu's internal transaction id, populated on terminal SUCCEEDED. */
    @Column(name = "veengu_transaction_id", length = 64)
    private String veenguTransactionId;

    /** Veengu's error code (e.g. NOT_SUFFICIENT_FUNDS), populated on FAILED. */
    @Column(name = "upstream_error_code", length = 64)
    private String upstreamErrorCode;

    @Column(name = "upstream_error_message", length = 500)
    private String upstreamErrorMessage;

    /** Idempotency key supplied by the caller via the Idempotency-Key header. */
    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "correlation_id", length = 64)
    private String correlationId;

    /** Booking-service's confirmation number, populated after the post-debit confirm. */
    @Column(name = "confirmation_number", length = 64)
    private String confirmationNumber;

    /**
     * The InnBucks 2D code the customer approves in their own app/USSD
     * ({@code code} from {@code POST /api/code/generate}). Echoed on the
     * {@code POST /payments} response — the FE renders it on the checkout
     * screen; there is no out-of-band delivery.
     */
    @Column(name = "innbucks_code", length = 32)
    private String innbucksCode;

    /**
     * InnBucks-side handle for the code ({@code authNumber} from generation) —
     * the {@code originalReference} the status poller queries with.
     */
    @Column(name = "code_auth_number", length = 64)
    private String codeAuthNumber;

    /**
     * Our local deadline for the open payment instrument — the InnBucks code
     * (issue time + configured TTL) or, on the card rail, the ZimSwitch
     * checkout (issue time + checkout TTL, under the gateway's 30-minute
     * ceiling). One column for both rails so the staleness sweeps and the
     * exception workbasket cover them identically. The poller expires a
     * positively-unpaid instrument shortly after this passes; rows whose
     * upstream status can't be read are NEVER auto-expired (see
     * ReconciliationJob — an UNKNOWN row might already be paid).
     */
    @Column(name = "code_expires_at")
    private Instant codeExpiresAt;

    /**
     * InnBucks-rendered QR image (base64) for this code — the Scan-to-Pay
     * twin of {@link #innbucksCode}. Persisted so a replay re-surfaces the
     * exact artifact the customer was shown (and the ledger keeps it for
     * disputes); a few KB per row, only while codes are in flight.
     * columnDefinition pins TEXT so a Hibernate-generated dev schema
     * (ddl-auto=update) matches V7 — a bare String maps to varchar(255),
     * which a real QR (multi-KB base64) overflows at the first payment.
     */
    @Column(name = "code_qr_base64", columnDefinition = "text")
    private String codeQrBase64;

    /**
     * ZimSwitch COPYandPAY checkout handle ({@code id} from
     * {@code POST /v1/checkouts}) — the card rail's twin of
     * {@link #codeAuthNumber}: the FE widget loads with it and every status
     * query keys on it. The status URL is ALWAYS rebuilt from this stored
     * value, never from a browser-supplied {@code resourcePath} (SSRF guard
     * — see docs/api/zimswitch-copyandpay.md).
     */
    @Column(name = "checkout_id", length = 64)
    private String checkoutId;

    /**
     * SRI digest for the widget script tag (returned when the checkout is
     * prepared with {@code integrity=true}). Persisted so a replay
     * re-surfaces the exact pinned script the FE first rendered.
     */
    @Column(name = "checkout_integrity", length = 128)
    private String checkoutIntegrity;

    /** Card brand the shopper actually paid with (status-response echo). */
    @Column(name = "card_brand", length = 32)
    private String cardBrand;

    /**
     * EcoCash EIP: OUR idempotency key for the charge request and the handle
     * every Query keys on — the EIP twin of {@link #codeAuthNumber} /
     * {@link #checkoutId}. Persisted BEFORE the upstream call (see
     * docs/api/ecocash-eip.md — a crash mid-call can leave a live PIN prompt
     * on the customer's phone, so the row must stay resolvable). Unique where
     * present (V14); the notify webhook looks rows up by this value.
     */
    @Column(name = "ecocash_client_correlator", length = 64)
    private String ecocashClientCorrelator;

    /**
     * EcoCash's own transaction reference (serverReferenceCode /
     * ecocashReference, e.g. {@code MP251117.0952.T0527795}) once a Query or
     * charge response reveals it — the handle a future refund keys on
     * ({@code originalEcocashReference}) and the support/dispute lookup value.
     */
    @Column(name = "ecocash_reference", length = 64)
    private String ecocashReference;

    /**
     * When the COPYandPAY status endpoint was last queried for this row.
     * The gateway allows TWO status reads per checkout per minute; the
     * reconciler poll and the customer-triggered instant check both gate on
     * this stamp so their combined rate stays inside that budget.
     */
    @Column(name = "card_status_checked_at")
    private Instant cardStatusCheckedAt;

    /**
     * When ZimSwitch declined a card on this row's checkout. The same
     * transition closes the row FAILED, so a stamped row is a declined card
     * and the response can say so instead of the generic failure. Written
     * only by {@code PaymentRecordService.markCardDeclined}. Rows stamped by
     * the 2026-11-17 build (#826) stayed open; none is open any more.
     */
    @Column(name = "card_declined_at")
    private Instant cardDeclinedAt;

    /**
     * Paynow (V19): our {@code merchanttrace}, 32 hex characters. Persisted
     * BEFORE the initiate call, so a payment whose reply never arrived can be
     * looked up by it ({@code /interface/trace}). Unique where present.
     */
    @Column(name = "paynow_trace", length = 32)
    private String paynowTrace;

    /** Paynow: where we POST to read the status. Always a pinned Paynow URL. */
    @Column(name = "paynow_poll_url", length = 512)
    private String paynowPollUrl;

    /** PAYNOW_CARD: the page on Paynow the customer pays on. */
    @Column(name = "paynow_browser_url", length = 512)
    private String paynowBrowserUrl;

    /** Paynow's own reference for the transaction, once known. */
    @Column(name = "paynow_reference", length = 64)
    private String paynowReference;

    /** OMARI: where we POST the code the customer types. */
    @Column(name = "paynow_otp_url", length = 512)
    private String paynowOtpUrl;

    /** OMARI: the reference of the code O'mari texted the customer (shown to them). */
    @Column(name = "paynow_otp_reference", length = 64)
    private String paynowOtpReference;

    /**
     * InnBucks code and EcoCash: when a poller last asked the rail about this
     * payment (TIC-184). Stamped before the rail is asked, so the pollers take
     * the least recently checked first and a flood of open payments cannot
     * hide a paid one. Written only by {@code PaymentRecordService.stampPolled}.
     */
    @Column(name = "poll_checked_at")
    private Instant pollCheckedAt;

    /** Paynow: when we last read this payment's status (spaces the checks). */
    @Column(name = "paynow_checked_at")
    private Instant paynowCheckedAt;

    /**
     * Paynow: when this payment was handed to an operator because money moved
     * after we closed or confirmed it (paid after close, refunded or disputed).
     * Set once, by {@code PaymentRecordService.flagPaynowOperatorCase}, so a
     * second update or re-check does not raise the same case again, and the
     * closed-payment re-check stops reading it. On a row we closed (FAILED or
     * EXPIRED) the only case is a payment made after we closed it, so the
     * payment's answer reads it as "the customer paid" (stage VERIFYING, never
     * "nothing was charged"). A new operator case on a closed row must keep
     * that true, or get its own column.
     */
    @Column(name = "paynow_flagged_at")
    private Instant paynowFlaggedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    /** When the one-time stuck-payment alert (operator email + customer
     *  WhatsApp) was sent for a COMPLETED_UNCONFIRMED row that keeps failing
     *  confirmation. Stamped on the attempt by UnconfirmedPaymentAlerter so
     *  the nightly reconciler never re-alerts. Null = never alerted. */
    @Column(name = "operator_alerted_at")
    private Instant operatorAlertedAt;

    @PrePersist
    void onCreate() {
        if (id == null) {
            id = UUID.randomUUID();
        }
        if (createdAt == null) {
            createdAt = Instant.now();
        }
        if (status == null) {
            status = PaymentStatus.PENDING;
        }
        // Rail default mirrors the V13 backfill: a row built without an
        // explicit rail is an InnBucks 2D-code payment.
        if (paymentRail == null) {
            paymentRail = PaymentRail.INNBUCKS_CODE;
        }
        // Order-identity defaults, mirroring the V12 backfill: a row built
        // the pre-generalization way (bookingId only) is a BOOKING payment
        // whose order ref is the booking UUID's canonical text form.
        if (orderType == null) {
            orderType = OrderType.BOOKING;
        }
        if (orderRef == null && bookingId != null) {
            orderRef = bookingId.toString();
        }
    }

    /**
     * Ledger state machine. Transition legality is enforced by
     * {@code PaymentRecordService} (terminal states are immutable; every
     * transition is journalled to {@code payment_event}).
     *
     * <ul>
     *   <li>{@link #PENDING} — row opened before the upstream call.</li>
     *   <li>{@link #SUCCEEDED} — money moved AND booking confirmed. Terminal.</li>
     *   <li>{@link #FAILED} — definitively no money moved (upstream rejected,
     *       or request never reached the processor). Terminal; frees the
     *       booking for a retry payment.</li>
     *   <li>{@link #IN_DOUBT} — the upstream call timed out or returned an
     *       unclassifiable outcome: money MAY have moved. Never auto-failed —
     *       only the reconciler (by querying the processor) or an operator
     *       may resolve it. Customer-facing status stays PROCESSING.</li>
     *   <li>{@link #COMPLETED_UNCONFIRMED} — money DEFINITELY moved (the
     *       customer paid the code) but the booking confirm failed. The
     *       reconciler retries the confirm and promotes to SUCCEEDED;
     *       sustained presence here is a page.</li>
     *   <li>{@link #TOKEN_ISSUED} — the 2D-code flow's waiting state: an
     *       InnBucks PAYMENT code was issued and delivered; the customer
     *       hasn't approved it yet. The poller resolves it (Paid →
     *       SUCCEEDED, Expired/Timed Out → EXPIRED). Occupies the booking's
     *       single payment slot.</li>
     *   <li>{@link #EXPIRED} — the code lapsed unpaid. Terminal; frees the
     *       booking slot for a fresh payment attempt (new code).</li>
     * </ul>
     *
     * <p>The remaining values ({@link #CONSENTED}, {@link #EXECUTING},
     * {@link #REQUIRES_AUTH}, {@link #REJECTED}) stay RESERVED with no
     * writer — declared so the DB CHECK constraint and the
     * one-active-payment-per-booking index already cover them.
     */
    public enum PaymentStatus {
        PENDING, SUCCEEDED, FAILED,
        IN_DOUBT, COMPLETED_UNCONFIRMED,
        TOKEN_ISSUED, CONSENTED, EXECUTING, REQUIRES_AUTH,
        REJECTED, EXPIRED
    }
}
