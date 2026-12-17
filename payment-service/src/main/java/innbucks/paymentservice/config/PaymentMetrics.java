package innbucks.paymentservice.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

/**
 * Business-level metrics for the payment domain. Spring Boot Actuator already
 * surfaces HTTP latency per endpoint at the controller level; these add the
 * payment-flow-specific signals so dashboards split shop-checkout failures by
 * cause and graph end-to-end duration with percentiles.
 *
 * <p>All names use the {@code payment.} prefix so they're isolated from the
 * loyalty.* series in /actuator/prometheus.
 */
@Component
public class PaymentMetrics {

    private final MeterRegistry registry;
    private final Timer shopCheckoutDuration;
    private final Counter auditIntegrityBroken;
    private final Counter auditChainBroken;

    public PaymentMetrics(MeterRegistry registry) {
        this.registry = registry;
        // Percentiles for the single most user-visible call in payment-service:
        // p95 spikes here mean loyalty-service is degraded, since payment-service
        // is otherwise just orchestration.
        this.shopCheckoutDuration = Timer.builder("payment.shop_checkout.duration")
                .description("End-to-end /payments/shop-checkout latency including the loyalty round-trip")
                .publishPercentiles(0.5, 0.95, 0.99)
                // Also publish the histogram _bucket series: the ShopCheckoutP95Slow /
                // P99Slow page alerts (prometheus/alerts.yaml) compute quantiles
                // server-side via histogram_quantile(), which reads
                // payment_shop_checkout_duration_seconds_bucket. Without this the
                // alert expressions evaluate against a series that never exists and
                // the p95<1s checkout SLO silently cannot fire.
                .publishPercentileHistogram()
                .register(registry);
        // OWASP A09 tamper signal from the audit-log HMAC verifier. The invariant
        // is zero, so ANY increase is page-worthy — someone altered/deleted a
        // payment audit_events row, or the audit.hmac-secret rotated without a re-seal.
        this.auditIntegrityBroken = Counter.builder("payment.audit.integrity.broken")
                .description("audit_events rows whose stored HMAC failed verification (tamper signal)")
                .baseUnit("rows")
                .register(registry);
        // Hash-chain break: a row was DELETED, REORDERED, or the tail truncated —
        // the chain link no longer recomputes. Ticket severity (not page like
        // content-tamper above): the surviving rows' content is still intact and
        // a break can also be a benign secret rotation without a re-chain, so it
        // warrants prompt investigation rather than an immediate page.
        this.auditChainBroken = Counter.builder("payment.audit.chain.broken")
                .description("audit_events chain links that failed to recompute (deletion/reorder signal)")
                .baseUnit("rows")
                .register(registry);
        // Paynow outcomes an operator must act on, registered at 0 so the alert
        // sees the first one (increase() cannot see a series' first sample).
        for (String outcome : PAYNOW_OPERATOR_OUTCOMES) {
            paynowResolutionCounter(outcome);
        }
        // Registered at 0 for the same reason: the first refusal after a deploy
        // must be visible to increase().
        for (String endpoint : PHONE_PROOF_ENDPOINTS) {
            phoneProofRefusedCounter(endpoint);
        }
        for (String outcome : LOYALTY_SESSION_REVOCATION_OUTCOMES) {
            loyaltySessionRevocationCounter(outcome);
        }
        // The EcoCash resolutions an alert reads (EcocashChargeUnqueryable),
        // registered at 0 so the first one is visible to increase().
        for (String outcome : ECOCASH_ALERTED_RESOLUTIONS) {
            ecocashResolutionCounter(outcome);
        }
    }

    /**
     * {@code payment.payments.ecocash_resolution} outcomes an alert reads: a
     * charge the client refuses to query, waiting ({@code unqueryable}) or
     * parked IN_DOUBT for an operator past its deadline
     * ({@code unqueryable_parked}).
     */
    public static final java.util.List<String> ECOCASH_ALERTED_RESOLUTIONS =
            java.util.List.of("unqueryable", "unqueryable_parked");

    /**
     * The endpoints that spend the caller's own points or money and so refuse
     * a session that did not prove its phone (bot-abuse review, 2026-12-16):
     * the {@code endpoint} tag of {@code payment.phone_proof.refused}.
     */
    public static final java.util.List<String> PHONE_PROOF_ENDPOINTS = java.util.List.of("shop-checkout");

    /**
     * Outcomes of reading loyalty's sign-out cutoff for a phone-scoped loyalty
     * session (2026-12-16): {@code revoked} (loyalty signed the phone out after
     * the token was issued, so it proves nothing) and {@code unavailable} (Redis
     * could not answer, so the token was allowed: its TTL is the bound).
     */
    public static final java.util.List<String> LOYALTY_SESSION_REVOCATION_OUTCOMES =
            java.util.List.of("revoked", "unavailable");

    /**
     * Paynow resolution outcomes that need a person: money paid on a payment
     * we had closed, money refunded or disputed after a confirmed booking (or
     * before we ever confirmed one), or a paid status whose amount or
     * reference is not ours. Alert PaynowPaymentNeedsOperator.
     */
    public static final java.util.List<String> PAYNOW_OPERATOR_OUTCOMES = java.util.List.of(
            "paid_after_close", "reversed_after_paid", "reversed_before_paid", "echo_mismatch");

    public Timer shopCheckoutDuration() {
        return shopCheckoutDuration;
    }

    /**
     * Counter for shop-checkout outcomes. Tags so dashboards split:
     *   - outcome={success, validation_failed, loyalty_rejected, loyalty_unavailable}
     *   - mode={cash, points, mixed, unknown}
     * A spike on outcome=loyalty_unavailable is a direct page-able event:
     * loyalty-service is down and customers can't pay.
     */
    public void incShopCheckout(String outcome, String mode) {
        Counter.builder("payment.shop_checkout")
                .description("Shop checkouts handled by payment-service, by outcome and payment mode")
                .tag("outcome", outcome)
                .tag("mode", mode)
                .register(registry)
                .increment();
    }

    /**
     * Counter incremented once per stale ticket-payment ledger row
     * (PENDING or IN_DOUBT past the reconciliation threshold) per scan.
     * IN_DOUBT is the louder of the two: it means an upstream debit call
     * timed out or returned an unclassifiable outcome and money MAY have
     * moved — any sustained non-zero value is a page.
     */
    public void incStalePayment(String status) {
        Counter.builder("payment.payments.stale")
                .description("Ticket-payment ledger rows stuck in a non-terminal state past the reconciliation threshold, by status")
                .tag("status", status == null ? "UNKNOWN" : status)
                .register(registry)
                .increment();
    }

    /**
     * Outcome of the reconciler's booking-confirm retry for
     * COMPLETED_UNCONFIRMED rows (money moved, booking not confirmed).
     * outcome={resolved, still_failing}. A steady drip of still_failing
     * means customers are debited without tickets — page and read the
     * booking-side rejection reason out of the WARN logs.
     */
    public void incUnconfirmedRetry(String outcome) {
        Counter.builder("payment.payments.unconfirmed_retry")
                .description("Reconciler retries of the booking confirm for money-moved-but-unconfirmed payments, by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * Outcome of each code-status poll pass over a TOKEN_ISSUED row.
     * outcome={paid, paid_unconfirmed, expired, still_pending, unknown,
     * unqueryable, error}. `paid` is the conversion signal; `expired` is the
     * abandon rate; a sustained drip of `unknown`/`error` means the InnBucks
     * status contract needs attention WHILE customer money may be waiting —
     * page on it. Rows behind `unknown` are deliberately never auto-expired.
     */
    public void incCodeResolution(String outcome) {
        Counter.builder("payment.payments.code_resolution")
                .description("Code-status poller resolutions of TOKEN_ISSUED payments, by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * ZimSwitch card-checkout preparation outcomes (the card rail's entry
     * point). outcome={prepared, prepare_refused, prepare_rejected,
     * prepare_transient, unconfigured}. `prepared` is the top of the card
     * funnel; a spike on `prepare_transient` means the gateway is degraded
     * and card customers can't start paying; `unconfigured` in prod means
     * the FE offers a rail the cell hasn't provisioned.
     */
    public void incCardCheckout(String outcome) {
        Counter.builder("payment.payments.card_checkout")
                .description("ZimSwitch card checkout preparations, by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * Outcome of each card-status resolution pass over a TOKEN_ISSUED card
     * row (poller or customer-triggered instant check).
     * outcome={paid, paid_unconfirmed, declined_closed, still_pending,
     * not_found_pending, expired, read_deferred, throttled_skip, echo_mismatch,
     * error}. `declined_closed` is every declined card: the decline closes the
     * attempt at once.
     * `paid` is the conversion signal; `expired` the abandon rate;
     * `echo_mismatch` is page-NOW territory (a paid read whose
     * amount/currency/reference echo disagrees with the ledger is parked
     * IN_DOUBT for an operator); a sustained `error` drip means the status
     * contract broke WHILE customer money may be waiting.
     */
    /**
     * Card returns to {@code POST /payments} on an open ZimSwitch checkout, by what
     * the request's {@code resourcePath} was: {@code absent} (none sent, a plain
     * re-POST), {@code matches} (the redirect for THIS checkout: the shopper is
     * back from ZimSwitch and the status is read) or {@code other} (a value naming
     * another checkout, ignored), plus {@code closed}: a return naming a checkout
     * whose attempt already ended, answered with how it ended (a result page
     * that POSTs its return twice). A result page that never sends it shows as
     * {@code absent} only, which is how a site that drops the redirect's
     * parameter is told apart from a gateway that never sent one.
     */
    public void incCardReturn(String resourcePath) {
        Counter.builder("payment.payments.card_return")
                .description("POST /payments on an open card checkout, by the resourcePath it carried")
                .tag("resource_path", resourcePath)
                .register(registry)
                .increment();
    }

    public void incCardResolution(String outcome) {
        Counter.builder("payment.payments.card_resolution")
                .description("Card-status resolutions of TOKEN_ISSUED ZimSwitch payments, by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * EcoCash EIP charge outcomes (the wallet rail's entry point).
     * outcome={charged, refused, ambiguous, unconfigured, no_notify_url}.
     * `charged` is the top of the funnel; `ambiguous` means the charge call
     * did not answer cleanly and the row is waiting on the Query poller — a
     * spike there means the gateway is degraded; `unconfigured`/
     * `no_notify_url` in prod means the FE offers a rail the cell hasn't
     * (fully) provisioned.
     */
    public void incEcocashCharge(String outcome) {
        Counter.builder("payment.payments.ecocash_charge")
                .description("EcoCash EIP charge attempts, by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * Outcome of each Query resolution pass over a TOKEN_ISSUED EcoCash row
     * (poller, customer-triggered instant check, or webhook trigger).
     * outcome={paid, paid_unconfirmed, failed, expired, still_pending,
     * not_found_pending, echo_mismatch, unknown, unqueryable,
     * unqueryable_parked, error}. `paid` is the
     * conversion signal; `failed` the rejection rate; `echo_mismatch` is
     * page-NOW territory (parked IN_DOUBT); a sustained `unknown`/`error`
     * drip means the status contract broke WHILE customer money may be
     * waiting. Rows behind `unknown` are deliberately never auto-expired.
     */
    public void incEcocashResolution(String outcome) {
        ecocashResolutionCounter(outcome).increment();
    }

    private Counter ecocashResolutionCounter(String outcome) {
        return Counter.builder("payment.payments.ecocash_resolution")
                .description("Query resolutions of TOKEN_ISSUED EcoCash payments, by outcome")
                .tag("outcome", outcome)
                .register(registry);
    }

    /**
     * Settlement-reconciliation run outcomes. status={clean, discrepant,
     * failed, skipped}. Anything other than a daily `clean` is actionable:
     * `discrepant` → read the recon_run row; `failed` → the statement fetch
     * broke (recon is blind); `skipped` → the merchant account id isn't
     * configured (recon never ran at all — fine in dev, a gap in prod).
     */
    public void incReconRun(String status) {
        Counter.builder("payment.recon.runs")
                .description("Settlement reconciliation runs, by outcome status")
                .tag("status", status)
                .register(registry)
                .increment();
    }

    /**
     * Per-discrepancy counter from settlement reconciliation.
     * type={ours_not_theirs, theirs_not_ours, amount_mismatch}. ANY non-zero
     * value is a page — ours_not_theirs means our ledger may overstate money
     * received; theirs_not_ours means a customer paid and got nothing.
     */
    public void incReconDiscrepancy(String type) {
        Counter.builder("payment.recon.discrepancies")
                .description("Settlement reconciliation discrepancies, by type")
                .tag("type", type)
                .register(registry)
                .increment();
    }

    /**
     * Paynow payment starts, by rail and outcome: started, refused (Paynow said
     * no; nothing created), declined (a wallet refused at the start, e.g.
     * insufficient balance), ambiguous (no answer; the status check resolves
     * it), unconfigured, unsupported_currency, number_limited.
     */
    public void incPaynowStart(String rail, String outcome) {
        Counter.builder("payment.payments.paynow_start")
                .description("Paynow payment starts, by rail and outcome")
                .tag("rail", rail)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * Paynow status checks, by outcome: paid, paid_unconfirmed, cancelled,
     * expired, still_open, not_found_open, unknown, error, plus the three in
     * {@link #PAYNOW_OPERATOR_OUTCOMES}, which are a person's to act on.
     */
    public void incPaynowResolution(String outcome) {
        paynowResolutionCounter(outcome).increment();
    }

    private Counter paynowResolutionCounter(String outcome) {
        return Counter.builder("payment.payments.paynow_resolution")
                .description("Paynow status checks of payments, by outcome")
                .tag("outcome", outcome)
                .register(registry);
    }

    /**
     * Status updates Paynow posted to our result URL: applied (we checked the
     * payment), ignored (no such payment, or nothing to do), bad_hash (not
     * signed with our key; ignored), retry (we could not check; answered 503
     * so Paynow sends it again).
     */
    public void incPaynowResultUpdate(String outcome) {
        Counter.builder("payment.payments.paynow_result_update")
                .description("Status updates Paynow posted to our result URL, by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * A call refused 403 {@code PHONE_NOT_PROVEN} because the session named a
     * phone it never proved (a typed one: shop staff, a Foundry registration, a
     * password sign-in), by {@code endpoint} (one of
     * {@link #PHONE_PROOF_ENDPOINTS}). Nothing was spent.
     */
    public void incPhoneProofRefused(String endpoint) {
        phoneProofRefusedCounter(endpoint).increment();
    }

    /**
     * A read of loyalty's sign-out cutoff for a phone-scoped loyalty session, by
     * {@code outcome} (one of {@link #LOYALTY_SESSION_REVOCATION_OUTCOMES}). A
     * sustained {@code unavailable} means signed-out sessions are not being
     * refused.
     */
    public void incLoyaltySessionRevocation(String outcome) {
        loyaltySessionRevocationCounter(outcome).increment();
    }

    private Counter loyaltySessionRevocationCounter(String outcome) {
        return Counter.builder("payment.loyalty_session_revocation")
                .description("Loyalty sign-out cutoffs read for a phone-scoped loyalty session, by outcome")
                .tag("outcome", outcome)
                .register(registry);
    }

    private Counter phoneProofRefusedCounter(String endpoint) {
        return Counter.builder("payment.phone_proof.refused")
                .description("Calls refused because the session did not prove the phone it names, by endpoint")
                .tag("endpoint", endpoint)
                .register(registry);
    }

    /** Called by the audit-integrity verifier for each row that fails HMAC checking. */
    public void auditIntegrityBroken(long count) {
        if (count > 0) auditIntegrityBroken.increment(count);
    }

    /** Called by the audit-integrity verifier for each broken hash-chain link
     *  (a deleted/reordered/truncated row). Ticket severity — see the counter's
     *  description in the constructor. */
    public void auditChainBroken(long count) {
        if (count > 0) auditChainBroken.increment(count);
    }
}
