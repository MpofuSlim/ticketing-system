package innbucks.paymentservice.service;

import innbucks.paymentservice.client.EcocashApiException;
import innbucks.paymentservice.client.EcocashApiTransientException;
import innbucks.paymentservice.client.EcocashChargeStatus;
import innbucks.paymentservice.client.EcocashEipClient;
import innbucks.paymentservice.client.EcocashProperties;
import innbucks.paymentservice.config.PaymentMetrics;
import innbucks.paymentservice.entity.Payment;
import innbucks.paymentservice.entity.PaymentRail;
import innbucks.paymentservice.order.ConfirmOutcome;
import innbucks.paymentservice.order.OrderGateway;
import innbucks.paymentservice.order.OrderGatewayRegistry;
import innbucks.paymentservice.order.OrderSnapshot;
import innbucks.paymentservice.order.OrderType;
import innbucks.paymentservice.service.EcocashPaymentService.EcocashCheckOutcome;
import innbucks.paymentservice.service.InnbucksPaymentService.InvalidPaymentRequestException;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Money rules of the EcoCash rail — the parts whose failure modes are double
 * charges or goods-against-disputed-money, each pinned as its own case
 * (rationale in docs/api/ecocash-eip.md):
 *
 * <ul>
 *   <li>the row is TOKEN_ISSUED (correlator persisted) BEFORE the charge
 *       call — the inverted ordering that keeps a crashed charge resolvable
 *       while a PIN prompt may be live on the customer's phone;</li>
 *   <li>an AMBIGUOUS charge outcome is never failed and never retried — the
 *       row stays open for the Query poller;</li>
 *   <li>an echo mismatch on a COMPLETED read parks IN_DOUBT and never
 *       confirms;</li>
 *   <li>still-pending / NOT_FOUND close the row ONLY past deadline + grace;
 *       UNKNOWN never closes it.</li>
 * </ul>
 */
class EcocashPaymentServiceTest {

    private final PaymentRecordService records = mock(PaymentRecordService.class);

    {
        // No recent prompts to the number unless a test says otherwise.
        when(records.recentEcocashCharges(any(), any()))
                .thenReturn(new PaymentRecordService.RecentCharges(0, null));
    }
    private final EcocashEipClient client = mock(EcocashEipClient.class);
    private final EcocashProperties properties = new EcocashProperties();
    private final OrderGatewayRegistry gateways = mock(OrderGatewayRegistry.class);
    private final CodePaymentResolutionService resolution = mock(CodePaymentResolutionService.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final PaymentMetrics metrics = new PaymentMetrics(registry);

    private final EcocashPaymentService service = new EcocashPaymentService(
            records, client, properties, gateways, resolution, metrics);

    private static final String CORRELATOR = "1763385010123456";

    private static Payment openEcocashRow(Instant expiresAt) {
        return Payment.builder()
                .id(UUID.randomUUID())
                .paymentReference("TKZ-PINKRUN26-4F3A2B1C0D9E")
                .paymentRail(PaymentRail.ECOCASH)
                .status(Payment.PaymentStatus.TOKEN_ISSUED)
                .ecocashClientCorrelator(CORRELATOR)
                .customerMsisdn("+263777222093")
                .amount(new BigDecimal("3.00"))
                .currency("USD")
                .createdAt(Instant.now().minus(Duration.ofMinutes(1)))
                .codeExpiresAt(expiresAt)
                .build();
    }

    private static EcocashChargeStatus status(EcocashChargeStatus.Outcome outcome,
                                              String total, String amount, String currency) {
        return new EcocashChargeStatus(outcome, outcome.name(), "MP251117.0952.T0527795",
                amount == null ? null : new BigDecimal(amount),
                total == null ? null : new BigDecimal(total),
                currency);
    }

    // -- startCharge ---------------------------------------------------------

    private OrderGateway payableGateway() {
        OrderGateway gateway = mock(OrderGateway.class);
        when(gateways.forType(OrderType.BOOKING)).thenReturn(gateway);
        String ref = UUID.randomUUID().toString();
        when(gateway.fetch(anyString())).thenReturn(new OrderSnapshot(
                ref, 300, "USD", "+263777222093", "PINKRUN26", "Pink Run ticket", true));
        return gateway;
    }

    @Test
    @DisplayName("the row is armed (TOKEN_ISSUED, correlator persisted) BEFORE the charge call — inverted ordering")
    void startCharge_armsRowBeforeUpstreamCall() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        payableGateway();
        Payment opened = openEcocashRow(null);
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(opened);
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        var outcome = service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString());

        assertThat(outcome.failed()).isFalse();
        InOrder inOrder = inOrder(records, client);
        inOrder.verify(records).openPendingUnderCap(any(), any(Payment.class));
        inOrder.verify(records).markEcocashChargeIssued(eq(opened.getId()), anyString(), any(Instant.class));
        inOrder.verify(client).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
        // The draft row itself carries the correlator (persisted at open).
        verify(records).openPendingUnderCap(any(), org.mockito.ArgumentMatchers.argThat(
                d -> d.getEcocashClientCorrelator() != null && !d.getEcocashClientCorrelator().isBlank()));
    }

    @Test
    @DisplayName("the prompt deadline is fixed ONCE, before the hold: the hold covers deadline + grace, the ledger records the same deadline")
    void startCharge_promptDeadlineFixedBeforeTheHold_andRecordedUnchanged() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        OrderGateway gateway = payableGateway();
        Payment opened = openEcocashRow(null);
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(opened);
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        Instant before = Instant.now();
        var outcome = service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString());
        Instant after = Instant.now();

        org.mockito.ArgumentCaptor<Instant> payableUntil = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(gateway).extendHold(anyString(), payableUntil.capture());
        org.mockito.ArgumentCaptor<Instant> recorded = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(records).markEcocashChargeIssued(eq(opened.getId()), anyString(), recorded.capture());
        // The resolver still confirms an approval up to deadline + grace, so
        // that is the prompt's last payable instant — and it is derived from
        // the very instant the ledger records, not a second clock reading.
        assertThat(payableUntil.getValue())
                .isEqualTo(recorded.getValue().plus(EcocashPaymentService.PROMPT_EXPIRY_GRACE));
        assertThat(outcome.promptExpiresAt()).isEqualTo(recorded.getValue());
        assertThat(recorded.getValue()).isBetween(
                before.plus(properties.getChargeTtl()), after.plus(properties.getChargeTtl()));
        InOrder inOrder = inOrder(gateway, records, client);
        inOrder.verify(gateway).extendHold(anyString(), any(Instant.class));
        inOrder.verify(records).openPendingUnderCap(any(), any(Payment.class));
        inOrder.verify(client).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("through the real booking gateway, an EcoCash prompt holds the seats for now + 10 minutes (5m prompt + 2m grace + 3m margin)")
    void startCharge_bookingSeatHold_isTenMinutes() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        UUID bookingId = UUID.randomUUID();
        innbucks.paymentservice.client.BookingServiceClient bookings =
                mock(innbucks.paymentservice.client.BookingServiceClient.class);
        innbucks.paymentservice.client.EventServiceClient events =
                mock(innbucks.paymentservice.client.EventServiceClient.class);
        when(events.getSettlementInfo(any())).thenReturn(java.util.Optional.empty());
        when(bookings.getBooking(bookingId)).thenReturn(java.util.Map.of(
                "totalAmount", new BigDecimal("3.00"), "currency", "USD", "phoneNumber", "+263777222093"));
        EcocashPaymentService overBookings = new EcocashPaymentService(records, client, properties,
                new OrderGatewayRegistry(List.of(
                        new innbucks.paymentservice.order.BookingOrderGateway(bookings, events, "USD"))),
                resolution, metrics);
        ReflectionTestUtils.setField(overBookings, "cellCurrency", "USD");
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(openEcocashRow(null));
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        Instant before = Instant.now();
        overBookings.startCharge(OrderType.BOOKING, bookingId.toString());
        Instant after = Instant.now();

        org.mockito.ArgumentCaptor<Instant> hold = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(bookings).extendHold(eq(bookingId), hold.capture());
        assertThat(hold.getValue()).isBetween(
                before.plus(Duration.ofMinutes(10)), after.plus(Duration.ofMinutes(10)));
    }

    @Test
    @DisplayName("a number at its prompt cap is 429: no hold, no ledger row, no prompt")
    void startCharge_numberAtItsPromptCap_is429_andHoldsNothing() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        OrderGateway gateway = payableGateway();
        // Five prompts in the window; the oldest leaves it in about 12 minutes.
        when(records.recentEcocashCharges(any(), any())).thenReturn(new PaymentRecordService.RecentCharges(
                5, Instant.now().minus(Duration.ofMinutes(3))));

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isInstanceOf(InvalidPaymentRequestException.class)
                .hasMessage("Too many EcoCash payment requests to this number. Try again in 12 minutes, "
                        + "or pay with an InnBucks code.")
                .extracting("statusCode").isEqualTo(429);

        verify(gateway, never()).extendHold(anyString(), any(Instant.class));
        verify(records, never()).openPendingUnderCap(any(), any());
        verify(client, never()).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("TIC-184: a request that passed the first count but finds the cap full at the insert is 429, and nothing is charged")
    void startCharge_capFullAtTheInsert_is429_andPromptsNothing() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        payableGateway();
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenThrow(
                new PaymentRecordService.PromptCapReachedException(new PaymentRecordService.RecentCharges(
                        5, Instant.now().minus(Duration.ofMinutes(3)))));

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isInstanceOf(InvalidPaymentRequestException.class)
                .hasMessage("Too many EcoCash payment requests to this number. Try again in 12 minutes, "
                        + "or pay with an InnBucks code.")
                .extracting("statusCode").isEqualTo(429);
        verify(records).openPendingUnderCap(org.mockito.ArgumentMatchers.argThat(
                cap -> cap != null && cap.max() == 5
                        && cap.rails().equals(java.util.List.of(PaymentRail.ECOCASH))), any(Payment.class));
        verify(client, never()).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("the cap counts every spelling of the payer's number, over the configured window")
    @SuppressWarnings("unchecked")
    void startCharge_promptCap_countsEverySpellingOfTheNumber() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        payableGateway();
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(openEcocashRow(null));
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));
        Instant before = Instant.now();

        service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString());

        var spellings = org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        var since = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(records).recentEcocashCharges(spellings.capture(), since.capture());
        assertThat((java.util.Collection<String>) spellings.getValue())
                .containsExactlyInAnyOrder("+263777222093", "263777222093", "0777222093", "777222093");
        assertThat(since.getValue()).isBetween(before.minus(Duration.ofMinutes(15)).minusSeconds(1),
                Instant.now().minus(Duration.ofMinutes(15)));
    }

    @Test
    @DisplayName("a cap of 0 switches it off: nothing is counted")
    void startCharge_promptCapOff_countsNothing() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        properties.setMaxPromptsPerNumber(0);
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        payableGateway();
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(openEcocashRow(null));
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        assertThat(service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()).failed()).isFalse();

        verify(records, never()).recentEcocashCharges(any(), any());
    }

    @Test
    @DisplayName("spellings: each Zimbabwean form maps to all four; anything else only to itself")
    void spellingsOf_coversTheZimbabweanForms() {
        for (String given : List.of("+263777222093", "263777222093", "0777222093", " 0777 222 093 ")) {
            assertThat(EcocashPaymentService.spellingsOf(given))
                    .contains("+263777222093", "263777222093", "0777222093", "777222093");
        }
        assertThat(EcocashPaymentService.spellingsOf("+447700900123")).containsExactly("+447700900123");
    }

    @Test
    @DisplayName("a refused hold pushes no prompt: no ledger row, no charge")
    void startCharge_holdRefused_pushesNoPrompt() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        OrderGateway gateway = payableGateway();
        org.mockito.Mockito.doThrow(new InvalidPaymentRequestException(
                        "Your booking has expired — please create a new booking and try again", 409))
                .when(gateway).extendHold(anyString(), any(Instant.class));

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isInstanceOf(InvalidPaymentRequestException.class)
                .extracting("statusCode").isEqualTo(409);

        verify(records, never()).openPendingUnderCap(any(), any());
        verify(records, never()).markEcocashChargeIssued(any(), anyString(), any());
        verify(client, never()).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("ambiguous charge outcome: row stays open for the poller — never failed, never retried")
    void startCharge_ambiguousLeavesRowOpen() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        payableGateway();
        Payment opened = openEcocashRow(null);
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(opened);
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenThrow(new EcocashApiTransientException("read timeout", 502));

        var outcome = service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString());

        // A prompt may be live on the customer's phone: the customer sees
        // PROCESSING and the Query poller resolves the truth.
        assertThat(outcome.failed()).isFalse();
        verify(records, never()).markFailed(any(), anyString(), anyString());
        verify(records).noteEvent(eq(opened.getId()), contains("ambiguous"));
    }

    @Test
    @DisplayName("active 4xx refusal: no prompt was pushed — FAILED, slot freed")
    void startCharge_refusedClosesFailed() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        payableGateway();
        Payment opened = openEcocashRow(null);
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(opened);
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenThrow(new EcocashApiException("EcoCash refused the charge: HTTP 400", 400));

        var outcome = service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString());

        assertThat(outcome.failed()).isTrue();
        verify(records).markFailed(eq(opened.getId()), eq("ecocash_refused"), anyString());
    }

    @Test
    @DisplayName("the PIN prompt names the product: a voucher reads InnRewards, a ticket reads Ticketize")
    void startCharge_promptNamesTheProduct() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        OrderGateway gateway = mock(OrderGateway.class);
        when(gateways.forType(OrderType.LOYALTY_VOUCHER)).thenReturn(gateway);
        when(gateway.fetch("VCH-E46F12CF3C1E")).thenReturn(new OrderSnapshot(
                "VCH-E46F12CF3C1E", 100, "USD", "+263777222093", "VCH", "Gift voucher E46F12CF3C1E", true));
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(openEcocashRow(null));
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "1.00", "USD"));

        service.startCharge(OrderType.LOYALTY_VOUCHER, "VCH-E46F12CF3C1E");

        verify(client).charge(anyString(), anyString(), anyLong(), anyString(), anyString(),
                eq("InnRewards voucher payment"));
        assertThat(EcocashPaymentService.promptDescription(OrderType.BOOKING))
                .isEqualTo("Ticketize online payment");
    }

    @Test
    @DisplayName("race loser on the active-order index: 409 'already in progress', no charge")
    void startCharge_activeOrderIndexRace_is409() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        payableGateway();
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenThrow(
                new org.springframework.dao.DataIntegrityViolationException(
                        "duplicate key value violates unique constraint \"uq_payment_active_order\""));

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isInstanceOf(InvalidPaymentRequestException.class)
                .hasMessageContaining("already in progress")
                .extracting("statusCode").isEqualTo(409);
        verify(client, never()).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("any other ledger refusal is a defect, never reported as 'already in progress'")
    void startCharge_checkConstraintRefusal_isNotARace() {
        // The staging failure, verbatim in shape: chk_payment_order_type
        // refused every LOYALTY_VOUCHER row and the 409 hid it.
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        payableGateway();
        var checkRefusal = new org.springframework.dao.DataIntegrityViolationException(
                "new row for relation \"payment\" violates check constraint \"chk_payment_order_type\"");
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenThrow(checkRefusal);

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isSameAs(checkRefusal);
        verify(client, never()).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("half-provisioned gate: credentials without a notify URL refuse BEFORE any ledger write")
    void startCharge_refusesWhenHalfProvisioned() {
        when(client.canStartCharge()).thenReturn(false);
        when(client.isConfigured()).thenReturn(true);

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isInstanceOf(InvalidPaymentRequestException.class)
                .hasMessageContaining("not available");
        verify(records, never()).openPendingUnderCap(any(), any());
    }

    // -- currency allow-list -------------------------------------------------
    //
    // An unsupported currencyCode does NOT come back from EcoCash as a business
    // rejection: preprod answers with their edge WAF's text/html "Request
    // Rejected" page, which EcocashEipClient correctly classifies as
    // INFRASTRUCTURE (transient) rather than a status. A row that reached the
    // wire would therefore sit in TOKEN_ISSUED forever, holding the order's ONLY
    // payment slot across all three rails — the customer could never pay for
    // that order by any method. So the refusal has to happen here, before the
    // hold, the ledger row and the call.

    private OrderGateway gatewayPricedIn(String currency) {
        OrderGateway gateway = mock(OrderGateway.class);
        when(gateways.forType(OrderType.BOOKING)).thenReturn(gateway);
        String ref = UUID.randomUUID().toString();
        when(gateway.fetch(anyString())).thenReturn(new OrderSnapshot(
                ref, 300, currency, "+263777222093", "PINKRUN26", "Pink Run ticket", true));
        return gateway;
    }

    @Test
    @DisplayName("an order priced in a currency EcoCash does not take: 422 BEFORE the hold, the ledger row and the wire")
    void startCharge_refusesUnsupportedOrderCurrency() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        OrderGateway gateway = gatewayPricedIn("ZAR");

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isInstanceOf(CurrencyNotAcceptedException.class)
                .hasMessage("EcoCash cannot take payment in ZAR — please use another payment method")
                .satisfies(e -> assertThat(((CurrencyNotAcceptedException) e).getCurrency()).isEqualTo("ZAR"));

        verify(gateway, never()).extendHold(anyString(), any());
        verify(records, never()).openPendingUnderCap(any(), any());
        verify(client, never()).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("the numeric ISO code is refused too — it is accepted upstream and would park every payment IN_DOUBT")
    void startCharge_refusesNumericIsoCurrency() {
        // The charge echoes "840" back verbatim while the QUERY normalises it to
        // "USD" — and the query echo is what echoMismatch compares against the
        // ledger string. Silently parks 100% of COMPLETED payments IN_DOUBT.
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        OrderGateway gateway = gatewayPricedIn("840");

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isInstanceOf(InvalidPaymentRequestException.class)
                .hasMessageContaining("840");

        verify(gateway, never()).extendHold(anyString(), any());
        verify(records, never()).openPendingUnderCap(any(), any());
    }

    @Test
    @DisplayName("an order with no currency falls back to the cell currency — and an unsupported cell currency is a 503, not a 422")
    void startCharge_unsupportedCellCurrencyIsADeploymentFault() {
        // Nothing the customer can fix and every EcoCash charge on the cell is
        // affected, so it reads as "not available on this deployment" — the same
        // shape as the half-provisioned refusal, not a per-order rejection.
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        OrderGateway gateway = gatewayPricedIn(null);
        ReflectionTestUtils.setField(service, "cellCurrency", "840");

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isInstanceOf(InvalidPaymentRequestException.class)
                .hasMessageContaining("not available on this deployment");

        verify(gateway, never()).extendHold(anyString(), any());
        verify(records, never()).openPendingUnderCap(any(), any());
    }

    @Test
    @DisplayName("an order with no currency and a SUPPORTED cell currency proceeds, and the ledger row carries the fallback")
    void startCharge_fallsBackToCellCurrency() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        gatewayPricedIn(null);
        ReflectionTestUtils.setField(service, "cellCurrency", "usd");
        Payment opened = openEcocashRow(null);
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(opened);
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        var outcome = service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString());

        assertThat(outcome.failed()).isFalse();
        // Canonicalised, so the ledger string is byte-identical to what the
        // query echo will report — the invariant echoMismatch rests on.
        verify(records).openPendingUnderCap(any(), org.mockito.ArgumentMatchers.argThat(
                d -> "USD".equals(d.getCurrency())));
    }

    @Test
    @DisplayName("a supported order currency is canonicalised once — ledger and wire get the same string")
    void startCharge_canonicalisesOrderCurrency() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        gatewayPricedIn(" usd ");
        Payment opened = openEcocashRow(null);
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(opened);
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString());

        verify(records).openPendingUnderCap(any(), org.mockito.ArgumentMatchers.argThat(
                d -> "USD".equals(d.getCurrency())));
        verify(client).charge(anyString(), anyString(), anyLong(), eq("USD"), anyString(), anyString());
    }

    @Test
    @DisplayName("a ZWG booking (TIC-180) is charged in ZWG: the ledger row and the wire carry ZWG")
    void startCharge_zwgBooking_chargesInZwg() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        when(client.isConfigured()).thenReturn(true);
        gatewayPricedIn("zwg");
        Payment opened = openEcocashRow(null);
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(opened);
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "ZWG"));

        service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString());

        verify(records).openPendingUnderCap(any(), org.mockito.ArgumentMatchers.argThat(
                d -> "ZWG".equals(d.getCurrency())));
        verify(client).charge(anyString(), anyString(), anyLong(), eq("ZWG"), anyString(), anyString());
    }

    @Test
    @DisplayName("boot guard: an EcoCash-incompatible cell currency is surfaced at startup, not at the first customer attempt")
    void bootGuard_logsUnsupportedCellCurrency() {
        ReflectionTestUtils.setField(service, "cellCurrency", "840");
        when(client.isConfigured()).thenReturn(true);

        assertThat(errorsFrom(service::warnOnUnsupportedCellCurrency))
                .anySatisfy(m -> assertThat(m).contains("840").contains("innbucks.currency"));
    }

    @Test
    @DisplayName("boot guard stays quiet for a supported cell currency, and on a cell where the rail is off")
    void bootGuard_quietWhenFine() {
        ReflectionTestUtils.setField(service, "cellCurrency", "USD");
        when(client.isConfigured()).thenReturn(true);
        assertThat(errorsFrom(service::warnOnUnsupportedCellCurrency)).isEmpty();

        // Rail not provisioned on this cell: the currency is irrelevant, and an
        // ERROR every operator has to learn to ignore is worse than none.
        ReflectionTestUtils.setField(service, "cellCurrency", "840");
        when(client.isConfigured()).thenReturn(false);
        assertThat(errorsFrom(service::warnOnUnsupportedCellCurrency)).isEmpty();
    }

    /** Captures the ERROR lines this service logs while {@code action} runs. */
    private static List<String> errorsFrom(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(EcocashPaymentService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
        return appender.list.stream()
                .filter(e -> e.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    // -- resolveOpenCharge ---------------------------------------------------

    @Test
    @DisplayName("COMPLETED with a clean echo: confirm then SUCCEEDED, EcoCash reference recorded")
    void resolve_completedConfirms() {
        Payment p = openEcocashRow(Instant.now().plus(Duration.ofMinutes(4)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(status(EcocashChargeStatus.Outcome.COMPLETED, "3.0", "3.0", "USD"));
        when(resolution.confirmOrder(p)).thenReturn(ConfirmOutcome.confirmed("INN-777"));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PAID);

        verify(records).recordEcocashReference(p.getId(), "MP251117.0952.T0527795");
        verify(records).markSucceeded(p.getId(), "MP251117.0952.T0527795", "INN-777");
        verify(records, never()).markInDoubt(any(), anyString());
    }

    @Test
    @DisplayName("COMPLETED but the confirm fails: COMPLETED_UNCONFIRMED for the shared retry sweep")
    void resolve_completedConfirmFailureParksUnconfirmed() {
        Payment p = openEcocashRow(Instant.now().plus(Duration.ofMinutes(4)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(status(EcocashChargeStatus.Outcome.COMPLETED, "3.0", "3.0", "USD"));
        when(resolution.confirmOrder(p)).thenReturn(ConfirmOutcome.unreachable("booking-service down"));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PAID);

        verify(records).markCompletedUnconfirmed(eq(p.getId()), eq("MP251117.0952.T0527795"), anyString());
        verify(records, never()).markSucceeded(any(), any(), any());
    }

    @Test
    @DisplayName("COMPLETED with an echo mismatch: parked IN_DOUBT — never confirmed, never guessed")
    void resolve_echoMismatchParksInDoubt() {
        Payment p = openEcocashRow(Instant.now().plus(Duration.ofMinutes(4)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(status(EcocashChargeStatus.Outcome.COMPLETED, "300.0", "300.0", "USD"));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PENDING);

        verify(records).markInDoubt(eq(p.getId()), contains("does not match the ledger"));
        verify(records, never()).markSucceeded(any(), any(), any());
        verify(records, never()).markCompletedUnconfirmed(any(), any(), any());
        verify(resolution, never()).confirmOrder(any());
    }

    @Test
    @DisplayName("FAILED: the positive 'subscriber rejected' answer — terminal FAILED, slot freed")
    void resolve_failedFreesSlot() {
        Payment p = openEcocashRow(Instant.now().plus(Duration.ofMinutes(4)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(status(EcocashChargeStatus.Outcome.FAILED, "0.0", "3.0", "USD"));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.EXPIRED);

        verify(records).markFailed(eq(p.getId()), eq("subscriber_rejected"), anyString());
    }

    @Test
    @DisplayName("still-pending before the deadline: row left alone")
    void resolve_pendingBeforeDeadlineLeavesRow() {
        Payment p = openEcocashRow(Instant.now().plus(Duration.ofMinutes(4)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.0", "USD"));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PENDING);
        verify(records, never()).markExpired(any(), anyString());
        verify(records, never()).markFailed(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("still-pending past deadline + grace: expired locally — upstream positively says unapproved")
    void resolve_pendingPastDeadlineExpires() {
        Payment p = openEcocashRow(Instant.now().minus(Duration.ofMinutes(10)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.0", "USD"));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.EXPIRED);
        verify(records).markExpired(eq(p.getId()), contains("closing unpaid"));
    }

    @Test
    @DisplayName("NOT_FOUND past deadline + grace: the positive 'no charge exists' answer frees the slot")
    void resolve_notFoundPastDeadlineExpires() {
        Payment p = openEcocashRow(Instant.now().minus(Duration.ofMinutes(10)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(new EcocashChargeStatus(EcocashChargeStatus.Outcome.NOT_FOUND,
                        "HTTP 404", null, null, null, null));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.EXPIRED);
        verify(records).markExpired(eq(p.getId()), contains("no charge was ever created"));
    }

    @Test
    @DisplayName("NOT_FOUND before the deadline: normal post-issue latency — row left alone")
    void resolve_notFoundBeforeDeadlineLeavesRow() {
        Payment p = openEcocashRow(Instant.now().plus(Duration.ofMinutes(4)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(new EcocashChargeStatus(EcocashChargeStatus.Outcome.NOT_FOUND,
                        "HTTP 404", null, null, null, null));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PENDING);
        verify(records, never()).markExpired(any(), anyString());
    }

    @Test
    @DisplayName("UNKNOWN never closes a row — even far past the deadline (the never-guess rule)")
    void resolve_unknownNeverCloses() {
        Payment p = openEcocashRow(Instant.now().minus(Duration.ofHours(3)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(new EcocashChargeStatus(EcocashChargeStatus.Outcome.UNKNOWN,
                        "unparseable body", null, null, null, null));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PENDING);
        verify(records, never()).markExpired(any(), anyString());
        verify(records, never()).markFailed(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("query errors leave the row for the next pass")
    void resolve_queryErrorLeavesRow() {
        Payment p = openEcocashRow(Instant.now().minus(Duration.ofHours(3)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenThrow(new EcocashApiTransientException("down", 503));

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PENDING);
        verify(records, never()).markExpired(any(), anyString());
    }

    @Test
    @DisplayName("a non-ECOCASH-shaped row is never queried")
    void resolve_ignoresRowsWithoutCorrelator() {
        Payment p = openEcocashRow(null);
        p.setEcocashClientCorrelator(null);

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PENDING);
        verify(client, never()).query(anyString(), anyString());
    }

    // -- the decline: EcoCash's reason is kept, and a declined order is not charged again at once --

    private static Payment declinedRow(Instant completedAt, String code, String message) {
        return Payment.builder()
                .id(UUID.randomUUID())
                .paymentReference("TKZ-PINKRUN26-0E734514DE7B")
                .paymentRail(PaymentRail.ECOCASH)
                .status(Payment.PaymentStatus.FAILED)
                .upstreamErrorCode(code)
                .upstreamErrorMessage(message)
                .completedAt(completedAt)
                .customerMsisdn("+263777222093")
                .amount(new BigDecimal("3.00"))
                .currency("USD")
                .build();
    }

    @Test
    @DisplayName("FAILED with EcoCash's reason: the reason is what the row keeps")
    void resolve_failedKeepsEcocashsReason() {
        Payment p = openEcocashRow(Instant.now().plus(Duration.ofMinutes(4)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR)).thenReturn(new EcocashChargeStatus(
                EcocashChargeStatus.Outcome.FAILED, "FAILED", "MP261028.1647.T9162268",
                new BigDecimal("3.00"), new BigDecimal("3.00"), "USD",
                "You have insufficient funds to complete this transaction."));

        service.resolveOpenCharge(p);

        verify(records).markFailed(p.getId(), "subscriber_rejected",
                "You have insufficient funds to complete this transaction.");
    }

    @Test
    @DisplayName("a charge EcoCash declined a minute ago: no new charge, no SMS — its reason comes back instead")
    void startCharge_afterARecentDecline_isRefusedWithTheReason() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        payableGateway();
        Payment declined = declinedRow(Instant.now().minus(Duration.ofSeconds(60)), "subscriber_rejected",
                "You have insufficient funds to complete this transaction.");
        when(records.latestOnRail(eq(OrderType.BOOKING), anyString(), eq(PaymentRail.ECOCASH)))
                .thenReturn(java.util.Optional.of(declined));

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()))
                .isInstanceOfSatisfying(EcocashPaymentService.EcocashDeclinedException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(400);
                    assertThat(e.declined()).isSameAs(declined);
                    assertThat(e.reason()).isEqualTo("You have insufficient funds to complete this transaction.");
                    assertThat(e.retryAfterSeconds()).isBetween(55L, 60L);
                    assertThat(e.getMessage()).isEqualTo("EcoCash: You have insufficient funds to complete this "
                            + "transaction. Try again in 1 minute, or pay with an InnBucks code.");
                });
        verify(records, never()).openPendingUnderCap(any(), any(Payment.class));
        verify(client, never()).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("past the hold, a declined order can be charged again")
    void startCharge_afterTheHold_charges() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        payableGateway();
        when(records.latestOnRail(eq(OrderType.BOOKING), anyString(), eq(PaymentRail.ECOCASH)))
                .thenReturn(java.util.Optional.of(declinedRow(Instant.now().minus(Duration.ofMinutes(3)),
                        "subscriber_rejected", "You have insufficient funds to complete this transaction.")));
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(openEcocashRow(null));
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        assertThat(service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString()).failed()).isFalse();
        verify(client).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("TIC-151: a payer number gets the PIN prompt and is recorded on the payment; the order's phone is not used")
    void startCharge_payerPhone_isPrompted() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        payableGateway();
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(openEcocashRow(null));
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        assertThat(service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString(), "+263781234567").failed())
                .isFalse();

        verify(client).charge(anyString(), eq("+263781234567"), anyLong(), anyString(), anyString(), anyString());
        verify(records).openPendingUnderCap(any(), org.mockito.ArgumentMatchers.argThat(
                d -> "+263781234567".equals(d.getCustomerMsisdn())));
    }

    @Test
    @DisplayName("TIC-151: a decline on the order's phone does not hold another wallet, but holds the same one")
    void startCharge_payerPhone_declineHoldIsPerNumber() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        payableGateway();
        when(records.latestOnRail(eq(OrderType.BOOKING), anyString(), eq(PaymentRail.ECOCASH)))
                .thenReturn(java.util.Optional.of(declinedRow(Instant.now().minus(Duration.ofSeconds(30)),
                        "subscriber_rejected", "You have insufficient funds to complete this transaction.")));
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(openEcocashRow(null));
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        // The declined row was +263777222093; the same phone in another spelling is held.
        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString(), "+263777222093"))
                .isInstanceOf(EcocashPaymentService.EcocashDeclinedException.class);
        verify(client, never()).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());

        // Another wallet starts at once.
        assertThat(service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString(), "+263781234567").failed())
                .isFalse();
        verify(client).charge(anyString(), eq("+263781234567"), anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("only EcoCash's own decline holds: a refusal before any prompt, or a switched-off hold, does not")
    void declineHold_onlyForEcocashDeclines() {
        Payment refused = declinedRow(Instant.now(), "ecocash_refused", "400 Bad Request");
        assertThat(service.declineHoldRemaining(refused)).isNull();

        Payment declined = declinedRow(Instant.now(), "subscriber_rejected", null);
        assertThat(service.declineHoldRemaining(declined)).isBetween(115L, 120L);
        assertThat(EcocashPaymentService.declineReason(declined)).isNull();

        properties.setDeclineHold(Duration.ZERO);
        assertThat(service.declineHoldRemaining(declined)).isNull();
    }

    @Test
    @DisplayName("an EcoCash FAILED without words of its own is never shown as the customer's reason")
    void declineReason_hidesOurOwnPlaceholder() {
        assertThat(EcocashPaymentService.declineReason(declinedRow(Instant.now(), "subscriber_rejected",
                EcocashPaymentService.DECLINED_WITHOUT_REASON))).isNull();
        assertThat(EcocashPaymentService.EcocashDeclinedException.message(null, 30))
                .isEqualTo("EcoCash declined the payment. Try again in 1 minute, or pay with an InnBucks code.");
        assertThat(EcocashPaymentService.EcocashDeclinedException.message("Wrong PIN", 119))
                .isEqualTo("EcoCash: Wrong PIN. Try again in 2 minutes, or pay with an InnBucks code.");
    }

    // -- the payer number: one canonical Zimbabwean mobile, checked before anything is held --

    private OrderGateway gatewayWithPhone(OrderType type, String phone) {
        OrderGateway gateway = mock(OrderGateway.class);
        when(gateways.forType(type)).thenReturn(gateway);
        when(gateway.fetch(anyString())).thenReturn(new OrderSnapshot(
                "MKT-7Q2K9", 300, "USD", phone, "PINKRUN26", "Market order", true));
        return gateway;
    }

    @Test
    @DisplayName("batch 4: an order phone typed with spaces is prompted, stored and capped as +263…")
    void startCharge_orderPhoneAsTyped_isCanonicalised() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        gatewayWithPhone(OrderType.MARKETPLACE, " 0777 222 093 ");
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(openEcocashRow(null));
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        assertThat(service.startCharge(OrderType.MARKETPLACE, "MKT-7Q2K9").failed()).isFalse();

        verify(client).charge(anyString(), eq("+263777222093"), anyLong(), anyString(), anyString(), anyString());
        verify(records).openPendingUnderCap(any(), org.mockito.ArgumentMatchers.argThat(
                d -> "+263777222093".equals(d.getCustomerMsisdn())));
    }

    @Test
    @DisplayName("batch 4: an order phone that is not a Zimbabwean mobile is 400 before the hold, the row and the wire")
    void startCharge_orderPhoneNotAZimbabweanMobile_is400_andHoldsNothing() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        for (String typed : List.of("+254712345678", "0242 123 456", "077-CALL-ME", "00263777222093")) {
            OrderGateway gateway = gatewayWithPhone(OrderType.LOYALTY_VOUCHER, typed);

            assertThatThrownBy(() -> service.startCharge(OrderType.LOYALTY_VOUCHER, "VCH-7Q2K9"))
                    .as(typed)
                    .isInstanceOf(InvalidPaymentRequestException.class)
                    .hasMessage("The phone number on this order is not a Zimbabwean mobile number. "
                            + "Enter the number to pay from as a Zimbabwean mobile number, like 0771234567.")
                    .extracting("statusCode").isEqualTo(400);
            verify(gateway, never()).extendHold(anyString(), any(Instant.class));
        }
        verify(records, never()).recentEcocashCharges(any(), any());
        verify(records, never()).openPendingUnderCap(any(), any());
        verify(client, never()).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
        assertThat(meter("bad_payer_phone")).isEqualTo(4.0);
    }

    @Test
    @DisplayName("batch 4: a payer number in another spelling is sent as +263…; one that is not a mobile is 400")
    void startCharge_payerPhone_isCanonicalisedOrRefused() {
        properties.setNotifyUrl("https://x.example/foundry/payments/ecocash/notify");
        when(client.canStartCharge()).thenReturn(true);
        payableGateway();
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenReturn(openEcocashRow(null));
        when(client.charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString()))
                .thenReturn(status(EcocashChargeStatus.Outcome.PENDING, "0.0", "3.00", "USD"));

        service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString(), "078 123 4567");
        verify(client).charge(anyString(), eq("+263781234567"), anyLong(), anyString(), anyString(), anyString());

        assertThatThrownBy(() -> service.startCharge(OrderType.BOOKING, UUID.randomUUID().toString(), "12345"))
                .isInstanceOf(InvalidPaymentRequestException.class)
                .hasMessage(PayerPhones.INVALID_MESSAGE)
                .extracting("statusCode").isEqualTo(400);
        verify(client).charge(anyString(), anyString(), anyLong(), anyString(), anyString(), anyString());
    }

    // -- a row the client refuses to query --

    private static EcocashChargeStatus unqueryable() {
        return new EcocashChargeStatus(EcocashChargeStatus.Outcome.UNKNOWN,
                EcocashChargeStatus.UNQUERYABLE, null, null, null, null);
    }

    @Test
    @DisplayName("batch 4: an unqueryable charge waits while its prompt may be live, and is never closed")
    void resolve_unqueryableBeforeDeadline_waits() {
        Payment p = openEcocashRow(Instant.now().plus(Duration.ofMinutes(3)));
        p.setCustomerMsisdn("0777 222 093");
        when(client.query(p.getCustomerMsisdn(), CORRELATOR)).thenReturn(unqueryable());

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PENDING);

        verify(records, never()).markInDoubt(any(), anyString());
        verify(records, never()).markExpired(any(), anyString());
        verify(records, never()).markFailed(any(), anyString(), anyString());
        assertThat(resolutionMeter("unqueryable")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("batch 4: past its deadline an unqueryable charge is parked IN_DOUBT for an operator, never closed")
    void resolve_unqueryablePastDeadline_parksInDoubt() {
        Payment p = openEcocashRow(Instant.now().minus(Duration.ofMinutes(10)));
        p.setCustomerMsisdn("0777 222 093");
        when(client.query(p.getCustomerMsisdn(), CORRELATOR)).thenReturn(unqueryable());

        assertThat(service.resolveOpenCharge(p)).isEqualTo(EcocashCheckOutcome.PENDING);

        verify(records).markInDoubt(eq(p.getId()), contains("clientCorrelator " + CORRELATOR));
        verify(records, never()).markExpired(any(), anyString());
        verify(records, never()).markFailed(any(), anyString(), anyString());
        assertThat(resolutionMeter("unqueryable_parked")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("an UNKNOWN that EcoCash itself answered is still never parked or closed")
    void resolve_unknownFromEcocash_isNotTreatedAsUnqueryable() {
        Payment p = openEcocashRow(Instant.now().minus(Duration.ofHours(3)));
        when(client.query(p.getCustomerMsisdn(), CORRELATOR))
                .thenReturn(new EcocashChargeStatus(EcocashChargeStatus.Outcome.UNKNOWN,
                        "unparseable body", null, null, null, null));

        service.resolveOpenCharge(p);

        verify(records, never()).markInDoubt(any(), anyString());
    }

    @Test
    @DisplayName("the alerted EcoCash resolutions exist at 0 before the first one")
    void alertedResolutions_areRegisteredAtZero() {
        for (String outcome : PaymentMetrics.ECOCASH_ALERTED_RESOLUTIONS) {
            assertThat(resolutionMeter(outcome)).as(outcome).isZero();
        }
    }

    private double meter(String outcome) {
        var c = registry.find("payment.payments.ecocash_charge").tag("outcome", outcome).counter();
        return c == null ? 0 : c.count();
    }

    private double resolutionMeter(String outcome) {
        var c = registry.find("payment.payments.ecocash_resolution").tag("outcome", outcome).counter();
        assertThat(c).as("payment.payments.ecocash_resolution{outcome=%s}", outcome).isNotNull();
        return c.count();
    }
}
