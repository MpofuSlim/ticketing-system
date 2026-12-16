package innbucks.paymentservice.service;

import innbucks.paymentservice.client.BookingServiceClient;
import innbucks.paymentservice.client.CodeGenerationResult;
import innbucks.paymentservice.client.InnbucksApiClient;
import innbucks.paymentservice.client.InnbucksApiException;
import innbucks.paymentservice.client.InnbucksApiTransientException;
import innbucks.paymentservice.dto.InnbucksPaymentResponse;
import innbucks.paymentservice.dto.InnbucksPaymentResponse.Status;
import innbucks.paymentservice.entity.Payment;
import innbucks.paymentservice.order.BookingOrderGateway;
import innbucks.paymentservice.order.OrderGatewayRegistry;
import innbucks.paymentservice.order.OrderType;
import innbucks.paymentservice.service.InnbucksPaymentService.InvalidPaymentRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Pins the 2D-code flow's ledger + safety discipline, now running through the
 * {@code OrderGatewayRegistry} with a REAL {@code BookingOrderGateway} over
 * mocked booking/event clients (so the booking product's behaviour is
 * asserted end to end through the generalized orchestration):
 * <ul>
 *   <li>happy path: PENDING → TOKEN_ISSUED with the code handles + QR
 *       echoed on the PROCESSING response — the FE renders both;</li>
 *   <li>amounts convert to CENTS exactly in the booking gateway (sub-cent
 *       precision refused) and a mismatched amount echo kills the payment
 *       BEFORE the FE ever sees the code — the 100x guard;</li>
 *   <li>generation failures (refusal/transient) close the row FAILED — no
 *       money moves on generate, the slot frees for a clean retry, and
 *       IN_DOUBT never arises in this flow;</li>
 *   <li>one active payment per (orderType, orderRef): pre-check 409 +
 *       race-loser 409 on the unique-index violation.</li>
 * </ul>
 *
 * <p>No notifier dependency — the response IS the delivery (FE shows the
 * code/QR on the checkout screen).
 */
class InnbucksPaymentServiceTest {

    private PaymentRecordService records;
    private InnbucksApiClient innbucksApi;
    private BookingServiceClient bookings;
    private innbucks.paymentservice.client.EventServiceClient events;
    private InnbucksPaymentService service;
    private CodePaymentResolutionService resolution;

    private final UUID bookingId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        records = mock(PaymentRecordService.class);
        innbucksApi = mock(InnbucksApiClient.class);
        bookings = mock(BookingServiceClient.class);
        events = mock(innbucks.paymentservice.client.EventServiceClient.class);
        // Settlement lookup defaults to "nothing found" — the reference then
        // carries the event-id tag (or legacy shape when the booking map has
        // no eventId), which is what most cases here exercise.
        org.mockito.Mockito.when(events.getSettlementInfo(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.Optional.empty());
        service = serviceWith("USD");

        lenient().when(records.hasActiveOrSucceededPayment(any(), anyString())).thenReturn(false);
        lenient().when(bookings.getBooking(bookingId)).thenReturn(Map.of(
                "totalAmount", new BigDecimal("50.00"), "currency", "USD"));
        lenient().when(records.openPending(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            p.setStatus(Payment.PaymentStatus.PENDING);
            return p;
        });
    }

    /** Service + REAL booking gateway (given cell currency) over the shared mocks. */
    private InnbucksPaymentService serviceWith(String cellCurrency) {
        BookingOrderGateway bookingGateway = new BookingOrderGateway(bookings, events, cellCurrency);
        OrderGatewayRegistry registry = new OrderGatewayRegistry(List.of(bookingGateway));
        resolution = new CodePaymentResolutionService(records, registry,
                new innbucks.paymentservice.config.PaymentMetrics(
                        new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
        InnbucksPaymentService s = new InnbucksPaymentService(records, innbucksApi, registry, resolution);
        ReflectionTestUtils.setField(s, "codeTtl", Duration.ofMinutes(10));
        ReflectionTestUtils.setField(s, "cellCurrency", cellCurrency);
        return s;
    }

    private InnbucksPaymentResponse processBooking(String msisdn) {
        return service.processPayment(OrderType.BOOKING, bookingId.toString(), msisdn, null);
    }

    private static CodeGenerationResult approved(String code, String authNumber, Long echoCents) {
        return new CodeGenerationResult(true, code, authNumber, "qr-base64-bytes", "414107", echoCents,
                "0", "Approved or completed successfully");
    }

    @Test
    void happyPath_issuesCode_marksTokenIssued_echoesCodeAndQrOnResponse() {
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), eq(5000L)))
                .thenReturn(approved("701285660", "1616800", 5000L));

        InnbucksPaymentResponse resp = processBooking("+263770000001");

        assertEquals(Status.PROCESSING, resp.getStatus());
        assertEquals("701285660", resp.getPaymentCode());
        assertEquals("qr-base64-bytes", resp.getPaymentQrCode(),
                "the InnBucks QR must ride along for Scan-to-Pay");
        assertNotNull(resp.getPaymentCodeExpiresAt());
        // Additive order identity on the internal outcome.
        assertEquals(OrderType.BOOKING, resp.getOrderType());
        assertEquals(bookingId.toString(), resp.getOrderRef());
        assertEquals(bookingId, resp.getBookingId(), "bookingId still echoed for BOOKING rows");
        // Ledger: code handles + QR + local deadline recorded on the transition.
        verify(records).markTokenIssued(any(UUID.class), eq("701285660"), eq("1616800"),
                eq("qr-base64-bytes"), any(Instant.class));
        verify(records, never()).markFailed(any(), anyString(), anyString());
        verify(records, never()).markInDoubt(any(), anyString());
    }

    @Test
    void bookingRow_carriesOrderIdentity_andBookingId() {
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(approved("701285660", "1616800", 5000L));

        processBooking("+263770000001");

        org.mockito.ArgumentCaptor<Payment> opened = org.mockito.ArgumentCaptor.forClass(Payment.class);
        verify(records).openPending(opened.capture());
        assertEquals(OrderType.BOOKING, opened.getValue().getOrderType());
        assertEquals(bookingId.toString(), opened.getValue().getOrderRef());
        assertEquals(bookingId, opened.getValue().getBookingId(),
                "booking_id stays populated for BOOKING rows (legacy echo)");
    }

    @Test
    void settlementCode_flowsIntoReferenceAndTitleIntoNarration() {
        UUID eventId = UUID.randomUUID();
        when(bookings.getBooking(bookingId)).thenReturn(Map.of(
                "totalAmount", new BigDecimal("50.00"), "currency", "USD",
                "eventId", eventId.toString()));
        when(events.getSettlementInfo(eventId)).thenReturn(java.util.Optional.of(
                new innbucks.paymentservice.client.EventServiceClient.EventSettlementInfo(
                        "PINKRUN26", "Chisipite Senior School Pink Fun Run")));
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(approved("701285660", "1616800", 5000L));

        processBooking("+263770000001");

        org.mockito.ArgumentCaptor<String> ref = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<String> narration = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(innbucksApi).generatePaymentCode(ref.capture(), narration.capture(), eq(5000L));
        assertTrue(ref.getValue().matches("TKZ-PINKRUN26-[0-9A-F]{12}"),
                "reference must group per event on the merchant statement: " + ref.getValue());
        assertTrue(narration.getValue().contains("Chisipite Senior School Pink Fun Run"),
                "narration must carry the event title: " + narration.getValue());
    }

    @Test
    void settlementLookupMiss_referenceFallsBackToEventIdTag_paymentUnblocked() {
        UUID eventId = UUID.fromString("20c96393-8ac8-480a-93d0-ef89981c53e0");
        when(bookings.getBooking(bookingId)).thenReturn(Map.of(
                "totalAmount", new BigDecimal("50.00"), "currency", "USD",
                "eventId", eventId.toString()));
        // events mock already returns Optional.empty() from setUp
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(approved("701285660", "1616800", 5000L));

        InnbucksPaymentResponse resp = processBooking("+263770000001");

        assertEquals(Status.PROCESSING, resp.getStatus());
        org.mockito.ArgumentCaptor<String> ref = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(innbucksApi).generatePaymentCode(ref.capture(), anyString(), eq(5000L));
        assertTrue(ref.getValue().matches("TKZ-20C96393-[0-9A-F]{12}"),
                "a settlement-lookup miss must degrade to the event-id tag, not block: " + ref.getValue());
    }

    @Test
    void amountsConvertToCentsExactly() {
        // 50.00 USD == 5000 cents — the generation call must carry cents.
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(approved("701285660", "1616800", null));

        processBooking("+263770000001");

        verify(innbucksApi).generatePaymentCode(anyString(), anyString(), eq(5000L));
    }

    @Test
    void subCentPrecision_isRefused_beforeAnyUpstreamCall() {
        when(bookings.getBooking(bookingId)).thenReturn(Map.of(
                "totalAmount", new BigDecimal("50.005"), "currency", "USD"));

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> processBooking("+263770000001"));

        assertEquals(422, ex.getStatusCode());
        verifyNoInteractions(innbucksApi);
    }

    @Test
    void amountEchoMismatch_failsRow_andNeverSurfacesTheCode() {
        // We asked for 5000 cents; the platform echoed 50 — whatever the
        // cause (unit drift, truncation), the live code is for the WRONG
        // amount. The FE must never see it.
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), eq(5000L)))
                .thenReturn(approved("701285660", "1616800", 50L));

        InnbucksPaymentResponse resp = processBooking("+263770000001");

        assertEquals(Status.FAILED, resp.getStatus());
        assertEquals("amount_mismatch", resp.getUpstreamCode());
        assertNull(resp.getPaymentCode());
        assertNull(resp.getPaymentQrCode());
        verify(records).markFailed(any(UUID.class), eq("amount_mismatch"), contains("5000"));
        verify(records, never()).markTokenIssued(any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void upstreamRefusal_failsRow_withUpstreamReason() {
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(new CodeGenerationResult(false, null, null, null, null, null,
                        "96", "Request failed, please try again later"));

        InnbucksPaymentResponse resp = processBooking("+263770000001");

        assertEquals(Status.FAILED, resp.getStatus());
        assertEquals("96", resp.getUpstreamCode());
        verify(records).markFailed(any(UUID.class), eq("96"), contains("Request failed"));
    }

    @Test
    void generationTransient_failsRow_andSurfaces503_neverInDoubt() {
        // Generation moves NO money: an orphaned upstream code reaches no
        // one (no out-of-band delivery) and self-expires, so FAILED (slot
        // freed) is correct — this flow never parks IN_DOUBT.
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenThrow(new InnbucksApiTransientException("innbucks 503", 503));

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> processBooking("+263770000001"));

        assertEquals(503, ex.getStatusCode());
        verify(records).markFailed(any(UUID.class), eq("innbucks_unreachable"), anyString());
        verify(records, never()).markInDoubt(any(), anyString());
    }

    @Test
    void generationRejected_failsRow_andSurfaces500() {
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenThrow(new InnbucksApiException("credentials rejected", 401));

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> processBooking("+263770000001"));

        assertEquals(500, ex.getStatusCode());
        verify(records).markFailed(any(UUID.class), eq("innbucks_rejected"), anyString());
    }

    @Test
    void activePaymentExists_rejected409_beforeAnyUpstreamCall() {
        when(records.hasActiveOrSucceededPayment(OrderType.BOOKING, bookingId.toString()))
                .thenReturn(true);

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> processBooking("+263770000001"));

        assertEquals(409, ex.getStatusCode());
        verifyNoInteractions(innbucksApi);
        verify(records, never()).openPending(any());
    }

    @Test
    void raceLoserOnUniqueIndex_mapsTo409() {
        when(records.openPending(any(Payment.class)))
                .thenThrow(new DataIntegrityViolationException("uq_payment_active_order"));

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> processBooking("+263770000001"));

        assertEquals(409, ex.getStatusCode());
        verify(innbucksApi, never()).generatePaymentCode(anyString(), anyString(), anyLong());
    }

    @Test
    void schemaRefusalOnOpenPending_isNotReportedAsARace() {
        // The staging failure: chk_payment_order_type refused every voucher
        // row and the 409 "already in progress" hid it. Only the active-order
        // index means another attempt holds the order; anything else escapes.
        DataIntegrityViolationException checkRefusal = new DataIntegrityViolationException(
                "new row for relation \"payment\" violates check constraint \"chk_payment_order_type\"");
        when(records.openPending(any(Payment.class))).thenThrow(checkRefusal);

        DataIntegrityViolationException ex = assertThrows(DataIntegrityViolationException.class,
                () -> processBooking("+263770000001"));

        assertSame(checkRefusal, ex);
        verify(innbucksApi, never()).generatePaymentCode(anyString(), anyString(), anyLong());
    }

    @Test
    void toCents_exactConversions() {
        assertEquals(5000L, BookingOrderGateway.toCents(new BigDecimal("50.00")));
        assertEquals(5000L, BookingOrderGateway.toCents(new BigDecimal("50")));
        assertEquals(1L, BookingOrderGateway.toCents(new BigDecimal("0.01")));
        assertEquals(123456789L, BookingOrderGateway.toCents(new BigDecimal("1234567.89")));
        assertThrows(InvalidPaymentRequestException.class,
                () -> BookingOrderGateway.toCents(new BigDecimal("50.005")));
    }

    @Test
    void holdExtensionRefused_409_paymentRefusedBeforeAnyLedgerWriteOrMint() {
        doThrow(new BookingServiceClient.BookingConfirmationException("Seat hold expired", 409))
                .when(bookings).extendHold(eq(bookingId), any(Instant.class));

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> processBooking("+263770000001"));

        assertEquals(409, ex.getStatusCode());
        // ZERO side effects: no ledger row, no code minted.
        verify(records, never()).openPending(any());
        verify(innbucksApi, never()).generatePaymentCode(anyString(), anyString(), anyLong());
    }

    @Test
    void holdExtensionUnreachable_503_paymentRefusedSafely() {
        doThrow(new BookingServiceClient.BookingConfirmationException("unreachable", 503))
                .when(bookings).extendHold(eq(bookingId), any(Instant.class));

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> processBooking("+263770000001"));

        assertEquals(503, ex.getStatusCode());
        verify(records, never()).openPending(any());
    }

    @Test
    void holdExtension_requestsCodeTtlPlusSafetyMargin() {
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(approved("701285660", "1616800", 5000L));

        Instant before = Instant.now();
        processBooking("+263770000001");
        Instant after = Instant.now();

        org.mockito.ArgumentCaptor<Instant> until = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(bookings).extendHold(eq(bookingId), until.capture());
        // ttl(10m) + margin(3m): the seat hold reaches now + 13m.
        assertFalse(until.getValue().isBefore(before.plus(Duration.ofMinutes(13))),
                "hold must outlive the code by the safety margin");
        assertFalse(until.getValue().isAfter(after.plus(Duration.ofMinutes(13))));
    }

    @Test
    void codeExpiry_isFixedOnce_beforeTheHold_andTheLedgerRecordsTheSameInstant() {
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(approved("701285660", "1616800", 5000L));

        InnbucksPaymentResponse resp = processBooking("+263770000001");

        org.mockito.ArgumentCaptor<Instant> hold = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(bookings).extendHold(eq(bookingId), hold.capture());
        org.mockito.ArgumentCaptor<Instant> recorded = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(records).markTokenIssued(any(UUID.class), anyString(), anyString(), anyString(), recorded.capture());
        // The code's deadline is the instant the hold was sized from — not a
        // second clock reading taken after the mint, which used to leave the
        // recorded deadline later than the one the hold covered.
        assertEquals(hold.getValue().minus(innbucks.paymentservice.order.OrderGateway.HOLD_SAFETY_MARGIN),
                recorded.getValue());
        assertEquals(java.time.LocalDateTime.ofInstant(recorded.getValue(), java.time.ZoneOffset.UTC),
                resp.getPaymentCodeExpiresAt(), "the FE countdown shows that same deadline");
        // ... and the hold is in place BEFORE the ledger row or the mint.
        org.mockito.InOrder order = inOrder(bookings, records, innbucksApi);
        order.verify(bookings).extendHold(eq(bookingId), any(Instant.class));
        order.verify(records).openPending(any(Payment.class));
        order.verify(innbucksApi).generatePaymentCode(anyString(), anyString(), anyLong());
    }

    @Test
    void noPayerMsisdn_anywhere_isRefused400_beforeHoldOrLedger() {
        // No override AND no phoneNumber on the booking → nothing to record
        // as the payer; refused before extend-hold, ledger or mint.
        when(bookings.getBooking(bookingId)).thenReturn(Map.of(
                "totalAmount", new BigDecimal("50.00"), "currency", "USD"));

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> service.processPayment(OrderType.BOOKING, bookingId.toString(), null, null));

        assertEquals(400, ex.getStatusCode());
        verify(bookings, never()).extendHold(any(), any());
        verify(records, never()).openPending(any());
        verifyNoInteractions(innbucksApi);
    }

    @Test
    void payerMsisdn_fallsBackToTheBookingsPhone_whenNoOverride() {
        when(bookings.getBooking(bookingId)).thenReturn(Map.of(
                "totalAmount", new BigDecimal("50.00"), "currency", "USD",
                "phoneNumber", "+263775550001"));
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(approved("701285660", "1616800", 5000L));

        service.processPayment(OrderType.BOOKING, bookingId.toString(), null, null);

        org.mockito.ArgumentCaptor<Payment> opened = org.mockito.ArgumentCaptor.forClass(Payment.class);
        verify(records).openPending(opened.capture());
        assertEquals("+263775550001", opened.getValue().getCustomerMsisdn(),
                "guest entry: the payer is the phone captured on the order");
    }

    private Payment openCodeRow() {
        Payment p = Payment.builder()
                .id(UUID.randomUUID())
                .paymentReference("TKT-PMT-" + UUID.randomUUID())
                .bookingId(bookingId)
                .customerMsisdn("+263770000001")
                .amount(new BigDecimal("50.00")).currency("USD")
                .status(Payment.PaymentStatus.TOKEN_ISSUED)
                .innbucksCode("701285660").codeAuthNumber("1616800")
                .build();
        return p;
    }

    @Test
    void instantCheck_paid_confirmsBookingAndPromotes() {
        Payment row = openCodeRow();
        when(innbucksApi.inquireCodeStatus("701285660"))
                .thenReturn(new innbucks.paymentservice.client.CodeStatusResult(
                        innbucks.paymentservice.client.CodeStatusResult.Status.PAID, "Paid", null));
        when(bookings.confirmBooking(eq(bookingId), any())).thenReturn(Map.of("confirmationNumber", "INN-X"));

        var outcome = service.tryResolveOpenCode(row);

        assertEquals(InnbucksPaymentService.InstantCheckOutcome.PAID, outcome);
        verify(records).markSucceeded(row.getId(), "1616800", "INN-X");
    }

    @Test
    void instantCheck_expiredUpstream_freesTheSlot() {
        Payment row = openCodeRow();
        when(innbucksApi.inquireCodeStatus("701285660"))
                .thenReturn(new innbucks.paymentservice.client.CodeStatusResult(
                        innbucks.paymentservice.client.CodeStatusResult.Status.EXPIRED, "Expired", null));

        var outcome = service.tryResolveOpenCode(row);

        assertEquals(InnbucksPaymentService.InstantCheckOutcome.EXPIRED, outcome);
        verify(records).markExpired(eq(row.getId()), contains("Expired"));
    }

    @Test
    void instantCheck_inquiryFailure_isConservativePending_rowUntouched() {
        Payment row = openCodeRow();
        when(innbucksApi.inquireCodeStatus("701285660"))
                .thenThrow(new InnbucksApiTransientException("circuit open", 503));

        var outcome = service.tryResolveOpenCode(row);

        assertEquals(InnbucksPaymentService.InstantCheckOutcome.PENDING, outcome);
        verify(records, never()).markSucceeded(any(), anyString(), any());
        verify(records, never()).markExpired(any(), anyString());
    }

    @Test
    void instantCheck_stillNew_isPending_neverGuesses() {
        Payment row = openCodeRow();
        when(innbucksApi.inquireCodeStatus("701285660"))
                .thenReturn(new innbucks.paymentservice.client.CodeStatusResult(
                        innbucks.paymentservice.client.CodeStatusResult.Status.NEW, "New", null));

        assertEquals(InnbucksPaymentService.InstantCheckOutcome.PENDING,
                service.tryResolveOpenCode(row));
        verifyNoInteractions(bookings);
    }

    @Test
    void bookingWithoutCurrency_usesTheCellCurrency_notHardcodedUsd() {
        // KE cell: booking carries no currency (single-country, no column), so
        // the payment must inherit the cell currency (KES), never a hardcoded USD.
        service = serviceWith("KES");
        when(bookings.getBooking(bookingId)).thenReturn(Map.of("totalAmount", new BigDecimal("40.00")));
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(approved("701285660", "1616800", 4000L));

        InnbucksPaymentResponse resp = processBooking("+254712345678");

        assertEquals("KES", resp.getCurrency());
        org.mockito.ArgumentCaptor<Payment> opened = org.mockito.ArgumentCaptor.forClass(Payment.class);
        verify(records).openPending(opened.capture());
        assertEquals("KES", opened.getValue().getCurrency());
    }

    @Test
    void orderPricedInAnotherCurrency_isRefused_beforeAnyCodeOrLedgerRow() {
        // The code API takes cents and NO currency: the code is charged in the
        // merchant account's currency (the cell's). A USD-priced booking on a
        // KES cell used to mint a code for 4000 KES-account cents and confirm
        // it as "USD 40.00 paid". Refused now, with nothing opened upstream.
        service = serviceWith("KES");
        when(bookings.getBooking(bookingId)).thenReturn(Map.of(
                "totalAmount", new BigDecimal("40.00"), "currency", "USD"));

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> processBooking("+254712345678"));

        assertEquals(422, ex.getStatusCode());
        assertEquals("InnBucks cannot take payment in USD — please use another payment method", ex.getMessage());
        verify(records, never()).openPending(any());
        verifyNoInteractions(innbucksApi);
    }

    @Test
    void aZwgBooking_isRefusedOnTheUsdCell_beforeAnyCodeOrLedgerRow() {
        // TIC-180: booking-service now prices a ZWG booking in ZWG and says so
        // ("currency":"ZWG"); the InnBucks code is charged in the USD merchant
        // account, so it must keep refusing it (the buyer pays by EcoCash or Paynow).
        service = serviceWith("USD");
        when(bookings.getBooking(bookingId)).thenReturn(Map.of(
                "totalAmount", new BigDecimal("268.00"), "currency", "ZWG"));

        InvalidPaymentRequestException ex = assertThrows(InvalidPaymentRequestException.class,
                () -> processBooking("+263771234567"));

        assertEquals(422, ex.getStatusCode());
        assertEquals("InnBucks cannot take payment in ZWG — please use another payment method", ex.getMessage());
        verify(records, never()).openPending(any());
        verifyNoInteractions(innbucksApi);
    }

    @Test
    void orderCurrency_matchingTheCell_isAcceptedCaseInsensitively() {
        service = serviceWith("KES");
        when(bookings.getBooking(bookingId)).thenReturn(Map.of(
                "totalAmount", new BigDecimal("40.00"), "currency", " kes "));
        when(innbucksApi.generatePaymentCode(anyString(), anyString(), anyLong()))
                .thenReturn(approved("701285660", "1616800", 4000L));

        InnbucksPaymentResponse resp = processBooking("+254712345678");

        assertEquals("KES", resp.getCurrency(), "the ledger stores the canonical code");
    }
}
