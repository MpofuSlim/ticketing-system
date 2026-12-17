package innbucks.paymentservice.controller;

import innbucks.paymentservice.client.BookingServiceClient.BookingConfirmationException;
import innbucks.paymentservice.client.LoyaltyServiceClient;
import innbucks.paymentservice.client.LoyaltyServiceClient.LoyaltyCheckoutException;
import innbucks.paymentservice.config.PaymentMetrics;
import innbucks.paymentservice.controller.OrderKeys.OrderKey;
import innbucks.paymentservice.dto.ApiResult;
import innbucks.paymentservice.dto.InnbucksPaymentResponse;
import innbucks.paymentservice.dto.PaymentMethod;
import innbucks.paymentservice.dto.PaymentRequest;
import innbucks.paymentservice.dto.PaymentResponse;
import innbucks.paymentservice.dto.ShopCheckoutRequest;
import innbucks.paymentservice.dto.ShopCheckoutResponse;
import innbucks.paymentservice.entity.Payment;
import innbucks.paymentservice.exception.BadRequestException;
import innbucks.paymentservice.order.OrderType;
import innbucks.paymentservice.repository.PaymentRepository;
import innbucks.paymentservice.service.InnbucksPaymentService;
import innbucks.paymentservice.service.InnbucksPaymentService.InvalidPaymentRequestException;
import innbucks.paymentservice.service.PaymentRecordService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Customer-facing payment endpoints.
 *
 * <ul>
 *   <li>{@code POST /payments} — checkout payment, the FE's public entry.
 *       <b>Collects real money</b> via the InnBucks 2D-code rail (Merchant
 *       API) for ANY product behind an {@code OrderGateway}: ticket bookings
 *       (the historical {@code bookingId} contract, unchanged), marketplace
 *       orders and loyalty voucher purchase orders (additive
 *       {@code orderType} + {@code orderRef}).
 *       An InnBucks PAYMENT code is issued for the order's total and the
 *       payer is the phone captured at order creation; the customer approves
 *       it in their own InnBucks app/USSD and the reconciler's poller
 *       confirms the order. Request/response shapes stay stub-compatible;
 *       {@code PROCESSING} is the one additive status value and
 *       {@code paymentCode} / {@code paymentCodeExpiresAt} /
 *       {@code orderType} / {@code orderRef} are additive fields. Idempotent
 *       replay: a double-tap on an already-paid/in-flight order returns that
 *       payment's receipt (with the live code if still awaiting approval),
 *       never an error.</li>
 *   <li>{@code POST /payments/shop-checkout} — pay at a shop with loyalty
 *       points. <b>Burns real loyalty points</b> via loyalty-service. A cash
 *       leg is refused: nothing here collects the cash, so it cannot earn.</li>
 * </ul>
 */
@RestController
@RequestMapping("/payments")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Payments", description = "Customer payment endpoints. POST /payments moves real money via the "
        + "InnBucks Bank API; shop checkout spends real loyalty points.")
public class PaymentController {

    private final LoyaltyServiceClient loyaltyServiceClient;
    private final PaymentMetrics metrics;
    /** Attempts that ended without taking money: what a return to a closed checkout is answered with. */
    private static final java.util.Set<Payment.PaymentStatus> TERMINAL_UNPAID = java.util.EnumSet.of(
            Payment.PaymentStatus.FAILED, Payment.PaymentStatus.EXPIRED, Payment.PaymentStatus.REJECTED);
    /** PENDING rows older than this with no code are crash leftovers, not in-flight requests. */
    private static final java.time.Duration PENDING_REPLAY_GRACE = java.time.Duration.ofSeconds(30);
    /**
     * The message for a card attempt ZimSwitch declined (stage DECLINED, the row
     * FAILED with {@code card_declined_at}). Also in the Swagger examples. Both
     * offers are true: the decline closed the attempt, so another card is a fresh
     * checkout on the same order and another rail can start at once.
     */
    static final String CARD_DECLINED_MESSAGE =
            "Your card was declined and you weren't charged. Try another card or pay another way.";

    /**
     * Shop checkout's 403 {@code PHONE_NOT_PROVEN} message: the session named a
     * phone it never proved, so it may not spend that phone's points. Also in
     * the Swagger example.
     */
    static final String POINTS_NEED_A_PROVEN_PHONE = "Sign in to the InnBucks app to pay with points.";

    /** Shop checkout's {@code endpoint} tag on {@code payment.phone_proof.refused}. */
    static final String SHOP_CHECKOUT_ENDPOINT = "shop-checkout";

    /** This deployment's currency (cell config) — defensive fallback only; the
     *  service always stamps the outcome's currency. Per-cell, never hardcoded USD. */
    @org.springframework.beans.factory.annotation.Value("${innbucks.currency:USD}")
    private String cellCurrency;

    private final InnbucksPaymentService innbucksPaymentService;
    private final innbucks.paymentservice.service.ZimswitchCardPaymentService zimswitchCardPaymentService;
    private final innbucks.paymentservice.client.ZimswitchProperties zimswitchProperties;
    private final innbucks.paymentservice.service.EcocashPaymentService ecocashPaymentService;
    private final PaymentRecordService paymentRecordService;
    private final PaymentRepository paymentRepository;

    /**
     * The Paynow rails (PAYNOW_CARD, ONEMONEY, OMARI). Setter-injected so the
     * many hand-built controllers in the tests keep compiling; the context
     * always injects it.
     */
    private innbucks.paymentservice.service.PaynowPaymentService paynowPaymentService;

    @org.springframework.beans.factory.annotation.Autowired
    void setPaynowPaymentService(innbucks.paymentservice.service.PaynowPaymentService paynowPaymentService) {
        this.paynowPaymentService = paynowPaymentService;
    }

    @PostMapping
    @Operation(
            summary = "Pay for an order — InnBucks 2D-code (default), ZimSwitch card, EcoCash, or Paynow (tickets)",
            description = "Public endpoint (no login required — guest checkout). Identify the order EXACTLY " +
                    "one way: `bookingId` (ticket bookings — the historical contract, unchanged) OR " +
                    "`orderType` + `orderRef` (additive; `MARKETPLACE` + the `MKT-...` order reference, or " +
                    "`LOYALTY_VOUCHER` + the `VCH-...` reference from POST /loyalty/vouchers/purchase — a " +
                    "gift voucher paid for before it exists; loyalty issues it, and sends its WhatsApp " +
                    "messages, the moment this payment confirms). " +
                    "\n\n**Rail selection (additive):** omit `paymentRail` (or send `INNBUCKS_CODE`) for the " +
                    "historical InnBucks code/QR flow described below. Send `paymentRail=ECOCASH` to charge " +
                    "the order's phone number via EcoCash: a wallet PIN prompt is pushed to the customer's " +
                    "phone, the response is `status=PROCESSING` with `promptExpiresAt`, and there is NOTHING " +
                    "to render — show \"approve the prompt on your phone\" and poll by re-POSTing this " +
                    "endpoint (each re-POST also triggers an instant upstream check). " +
                    "Send `paymentRail=ZIMSWITCH_CARD` to " +
                    "pay by card: the response carries COPYandPAY widget artifacts (`checkoutId`, " +
                    "`checkoutScriptUrl`, `checkoutIntegrity`, `checkoutBrands`, `shopperResultUrl`) — render " +
                    "the script + `<form class=\"paymentWidgets\" data-brands=\"{checkoutBrands}\" " +
                    "action=\"{shopperResultUrl}\">`; card data goes browser→gateway and never touches this " +
                    "API. When ZimSwitch sends the shopper back to `shopperResultUrl`, re-POST this endpoint " +
                    "ONCE with the same order key plus that page's `resourcePath` query parameter, as it " +
                    "arrived: that is the moment the backend checks the payment with ZimSwitch (server-side; " +
                    "the redirect itself proves nothing) and replies SUCCESS/PROCESSING. A re-POST without " +
                    "`resourcePath` never checks a card payment before its checkout's 30 minutes are up — " +
                    "a check while the shopper is still on the card form kills the form — so follow progress " +
                    "with `GET /payments/{transactionId}`, not by re-POSTing. " +
                    "\n\n**Paynow (ticket bookings only, additive):** send `paymentRail=PAYNOW_CARD` to pay on " +
                    "Paynow's own card page: the response carries `redirectUrl`; send the browser there (a " +
                    "full redirect, not a frame). Keep this response's `transactionId` (sessionStorage) before " +
                    "you redirect: Paynow brings the customer back to the website's return page with NO " +
                    "payment id on the URL, and never put one there yourself (history, analytics and logs " +
                    "would keep it). The return itself proves nothing, so that page follows " +
                    "`GET /payments/{transactionId}` until `stage` is COMPLETED or DECLINED. " +
                    "`checkoutExpiresAt` is when we stop waiting. Send `paymentRail=ONEMONEY` for a OneMoney " +
                    "prompt on the booking's phone: nothing to render, `promptExpiresAt` drives the countdown. " +
                    "Send `paymentRail=OMARI` and O'mari texts the booking's phone a code: " +
                    "show a code box with `otpReference` beside it and send the code to " +
                    "`POST /payments/{transactionId}/otp`. Follow both with `GET /payments/{transactionId}`, " +
                    "not by re-POSTing. A OneMoney or O'mari attempt the customer cancelled or their wallet " +
                    "declined holds a new one on that option for 2 minutes: a POST meanwhile is a 400 with " +
                    "the declined attempt (stage `DECLINED`, `retryAfterSeconds`); another payment option " +
                    "works at once. A marketplace or voucher order on these options is a 400. " +
                    "\n\n**Pay from this number (ECOCASH, ONEMONEY, OMARI):** send optional `payerPhone` " +
                    "to prompt (or text the code to) another wallet than the order's phone. The tickets still " +
                    "go to the order's phone. Any spelling of a Zimbabwean mobile; anything else is a 400. " +
                    "Ignored on every other rail. A decline holds the option only for the same number. " +
                    "Paynow's card page can outlive our deadline: a card attempt we closed is looked at once " +
                    "more before anything new starts for its booking, and once Paynow reports such an attempt " +
                    "paid, every POST for that booking answers it (stage `VERIFYING`, \"don't pay again\") on " +
                    "every rail and starts nothing. " +
                    "\n\nOne active payment per order across ALL rails: while an attempt is open on one rail, " +
                    "POSTing with the other returns the open attempt unchanged; switch rails once it lapses. " +
                    "Amount and currency are read server-side from the order. An InnBucks PAYMENT code is " +
                    "issued for the order's total; the customer approves it in their own InnBucks app " +
                    "(Scan-to-Pay or Pay by Code). The normal response is `status=PROCESSING` with " +
                    "`paymentCode`, `paymentCodeExpiresAt` and `paymentQrCode` — the FE renders both the " +
                    "typed code and the InnBucks-rendered QR (base64) on the checkout screen. No out-of-band " +
                    "delivery: the response IS the delivery.\n\n" +
                    "**Branch on `stage`, never on `message`.** `status` is the coarse historical " +
                    "contract and its `PROCESSING` value covers six different situations; `message` is " +
                    "human prose that gets reworded and localised. The additive `stage` field is the " +
                    "machine-readable discriminator, and `fundsCaptured` answers the money question " +
                    "directly:\n\n" +
                    "| `stage` | `fundsCaptured` | meaning |\n" +
                    "|---|---|---|\n" +
                    "| `AWAITING_PAYMENT` | `false` | instrument live — render the code/QR or the card widget |\n" +
                    "| `IN_PROGRESS` | `false` | request in flight, no instrument yet — retry shortly |\n" +
                    "| `INSTRUMENT_EXPIRED` | `null` | our deadline passed, upstream outcome NOT yet resolved — slot still held |\n" +
                    "| `PAYMENT_UNAVAILABLE` | `false` | cannot present an instrument (config/outage) — do NOT auto-retry |\n" +
                    "| `PAYMENT_RECEIVED` | `true` | **money captured**, order confirming — the confident receipt screen |\n" +
                    "| `COMPLETED` | `true` | captured AND confirmed (pairs with `status=SUCCESS`) |\n" +
                    "| `VERIFYING` | `null` | **UNKNOWN** — money may or may not have moved; direct to support |\n\n" +
                    "`fundsCaptured` is deliberately nullable: `null` means we genuinely do not know, and " +
                    "reporting `false` there would tell a customer who may have paid that nothing was " +
                    "charged. Note `INSTRUMENT_EXPIRED` is `null`, not `false` — a client only ever sees " +
                    "it while the reconciler has not concluded the instrument went unpaid (a row proven " +
                    "unpaid goes terminal and is not replayed), and the order's payment slot is still " +
                    "held, so re-POSTing returns the same state rather than minting a fresh instrument. " +
                    "For an unrecognised `stage`, do NOT assume a money answer — read `fundsCaptured` and " +
                    "treat `null` as unknown.\n\n" +
                    "**How the FE knows it's done (status lifecycle):** this endpoint returns `PROCESSING` " +
                    "immediately; it does NOT block until payment. The customer then approves the code in " +
                    "their InnBucks app, and a background poller confirms the order within ~20s. For " +
                    "bookings, **poll the booking** by the `bookingId` it created — " +
                    "`GET /bookings/public/{id}` (guest, no login) or `GET /bookings/{id}` (logged-in) — " +
                    "until its status flips to `CONFIRMED` (carrying the confirmation number); for " +
                    "marketplace orders, poll the order by its `orderRef` until it reports `PAID`. Behind " +
                    "the scenes the InnBucks code moves New → Claimed/Paid (both mean the customer paid) → " +
                    "order confirmed; or New → Expired/Timed Out (unpaid) → the code lapses and the FE can " +
                    "offer Pay again. Stop polling once the order is confirmed, or shortly after " +
                    "`paymentCodeExpiresAt` passes while still unconfirmed.\n\n" +
                    "Replay-safe: paying an already-paid or in-flight order returns that payment's receipt, " +
                    "including the live code + QR while it's still awaiting approval. If the code expires " +
                    "unpaid, the payment closes and POSTing again issues a fresh code."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Code issued (PROCESSING), or replay of a completed payment (SUCCESS)",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = PaymentResponse.class),
                            examples = {
                                    @ExampleObject(name = "Booking — code issued, awaiting customer approval", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Approve the payment in your InnBucks app to complete your booking",
                                              "data": {
                                                "transactionId": "f0e1d2c3-4567-890a-bcde-f01234567890",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "PROCESSING",
                                                "stage": "AWAITING_PAYMENT",
                                                "fundsCaptured": false,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-06-11T15:48:00",
                                                "paymentCode": "701285660",
                                                "paymentCodeExpiresAt": "2026-06-11T15:58:00",
                                                "paymentQrCode": "iVBORw0KGgoAAAANSUhEUg..."
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Booking — replay after the customer approved", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Payment processed successfully",
                                              "data": {
                                                "transactionId": "f0e1d2c3-4567-890a-bcde-f01234567890",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "SUCCESS",
                                                "stage": "COMPLETED",
                                                "fundsCaptured": true,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": "INN-20260611-AB12CD",
                                                "processedAt": "2026-06-11T15:52:00",
                                                "paymentCode": null,
                                                "paymentCodeExpiresAt": null,
                                                "paymentQrCode": null
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Money IS in, order confirming — the confident receipt screen", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Payment received; your booking is being confirmed",
                                              "data": {
                                                "transactionId": "f0e1d2c3-4567-890a-bcde-f01234567890",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "PROCESSING",
                                                "stage": "PAYMENT_RECEIVED",
                                                "fundsCaptured": true,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-06-11T15:52:00Z"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Outcome UNKNOWN — fundsCaptured is an explicit null, never coerce it to false", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Your payment is being verified — contact support if this persists",
                                              "data": {
                                                "transactionId": "f0e1d2c3-4567-890a-bcde-f01234567890",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "PROCESSING",
                                                "stage": "VERIFYING",
                                                "fundsCaptured": null,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-06-11T15:52:00Z"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Booking — card checkout issued (request: {\"bookingId\":\"a3b9c1d2-...\",\"paymentRail\":\"ZIMSWITCH_CARD\"})", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Enter your card details to complete your booking",
                                              "data": {
                                                "transactionId": "f0e1d2c3-4567-890a-bcde-f01234567890",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "PROCESSING",
                                                "stage": "AWAITING_PAYMENT",
                                                "fundsCaptured": false,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-06-11T15:48:00",
                                                "paymentRail": "ZIMSWITCH_CARD",
                                                "checkoutId": "8a82944a4cc25ebf014cc2c782423202",
                                                "checkoutScriptUrl": "https://eu-test.oppwa.com/v1/paymentWidgets.js?checkoutId=8a82944a4cc25ebf014cc2c782423202",
                                                "checkoutIntegrity": "sha384-3phAZzHTYFuLtHT2AzM5PIYjPLGtqcBQXAq7fbQw0QHIhJEQZUJEG52uV6uWBSQE",
                                                "checkoutBrands": "PRIVATE_LABEL",
                                                "shopperResultUrl": "https://tickets.example.co.zw/checkout/card-result",
                                                "checkoutExpiresAt": "2026-06-11T16:16:00"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Booking — card paid, shopper back on the result page (request: {\"bookingId\":\"a3b9c1d2-...\",\"paymentRail\":\"ZIMSWITCH_CARD\",\"resourcePath\":\"/v1/checkouts/8a82944a4cc25ebf014cc2c782423202/payment\"})", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Payment processed successfully",
                                              "data": {
                                                "transactionId": "f0e1d2c3-4567-890a-bcde-f01234567890",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "SUCCESS",
                                                "stage": "COMPLETED",
                                                "fundsCaptured": true,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": "INN-20260611-AB12CD",
                                                "processedAt": "2026-06-11T15:52:00",
                                                "paymentRail": "ZIMSWITCH_CARD"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Booking — card declined, shopper back on the result page (same request as above). The attempt is closed: POST again for another card or another rail", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Your card was declined and you weren't charged. Try another card or pay another way.",
                                              "data": {
                                                "transactionId": "f0e1d2c3-4567-890a-bcde-f01234567890",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "FAILED",
                                                "stage": "DECLINED",
                                                "fundsCaptured": false,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-06-11T15:52:00",
                                                "paymentRail": "ZIMSWITCH_CARD"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Booking — EcoCash prompt pushed (request: {\"bookingId\":\"a3b9c1d2-...\",\"paymentRail\":\"ECOCASH\"})", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Approve the payment prompt on your phone to complete your booking",
                                              "data": {
                                                "transactionId": "c4d5e6f7-8901-2345-6789-abcdef012345",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "PROCESSING",
                                                "stage": "AWAITING_PAYMENT",
                                                "fundsCaptured": false,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-06-11T15:48:00Z",
                                                "paymentRail": "ECOCASH",
                                                "promptExpiresAt": "2026-06-11T15:53:00Z"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Booking — Paynow card page (request: {\"bookingId\":\"a3b9c1d2-...\",\"paymentRail\":\"PAYNOW_CARD\"}). Redirect the browser to redirectUrl", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Pay on the Paynow page to complete your booking",
                                              "data": {
                                                "transactionId": "d1e2f3a4-5678-90ab-cdef-0123456789ab",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "PROCESSING",
                                                "stage": "AWAITING_PAYMENT",
                                                "fundsCaptured": false,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-06-11T17:48:00+02:00",
                                                "paymentRail": "PAYNOW_CARD",
                                                "redirectUrl": "https://www.paynow.co.zw/Payment/ConfirmPayment/9510",
                                                "checkoutExpiresAt": "2026-06-11T18:18:00+02:00"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Booking — OneMoney prompt sent (request: {\"bookingId\":\"a3b9c1d2-...\",\"paymentRail\":\"ONEMONEY\"})", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Approve the OneMoney prompt on your phone to complete your booking",
                                              "data": {
                                                "transactionId": "e2f3a4b5-6789-0abc-def0-123456789abc",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "PROCESSING",
                                                "stage": "AWAITING_PAYMENT",
                                                "fundsCaptured": false,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-06-11T17:48:00+02:00",
                                                "paymentRail": "ONEMONEY",
                                                "promptExpiresAt": "2026-06-11T17:58:00+02:00"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Booking — O'mari code texted (request: {\"bookingId\":\"a3b9c1d2-...\",\"paymentRail\":\"OMARI\"}). Send the code to POST /payments/{transactionId}/otp", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Enter the code O'mari sent to your phone to complete your booking",
                                              "data": {
                                                "transactionId": "f3a4b5c6-7890-abcd-ef01-23456789abcd",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "PROCESSING",
                                                "stage": "AWAITING_PAYMENT",
                                                "fundsCaptured": false,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-06-11T17:48:00+02:00",
                                                "paymentRail": "OMARI",
                                                "promptExpiresAt": "2026-06-11T17:58:00+02:00",
                                                "otpReference": "OTP-7731"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Marketplace order — code issued (request: {\"orderType\":\"MARKETPLACE\",\"orderRef\":\"MKT-4F9A1C22B7D3\"})", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Approve the payment in your InnBucks app to complete your order",
                                              "data": {
                                                "transactionId": "b7d3e8a1-9c2f-4e5d-8a6b-1f0c9d8e7a65",
                                                "bookingId": null,
                                                "orderType": "MARKETPLACE",
                                                "orderRef": "MKT-4F9A1C22B7D3",
                                                "status": "PROCESSING",
                                                "stage": "AWAITING_PAYMENT",
                                                "fundsCaptured": false,
                                                "amountPaid": 35.50,
                                                "currency": "USD",
                                                "confirmationNumber": null,
                                                "processedAt": "2026-08-05T10:30:00",
                                                "paymentCode": "701442918",
                                                "paymentCodeExpiresAt": "2026-08-05T10:40:00",
                                                "paymentQrCode": "iVBORw0KGgoAAAANSUhEUg..."
                                              }
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Validation error (order identification), or a rejected payment (stub error "
                            + "vocabulary: declines surface as 400 + reason). A lapsed hold is never a 400 — "
                            + "see 409",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "No order identified", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Provide exactly one of bookingId or orderType + orderRef (orderType and orderRef go together)",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Both shapes supplied", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Provide exactly one of bookingId or orderType + orderRef — not both",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "payerPhone is not a Zimbabwean mobile", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Enter the number to pay from as a Zimbabwean mobile number, like 0771234567.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "This method cannot take the order's currency (TIC-181) — data.errorCode CURRENCY_NOT_ACCEPTED, data.currency the order's ISO code; offer another method. Every rail answers it this way: InnBucks code and card (cell currency only), EcoCash, Paynow rails with no integration for it", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "InnBucks cannot take payment in ZiG — please use another payment method",
                                              "data": { "errorCode": "CURRENCY_NOT_ACCEPTED", "currency": "ZWG" }
                                            }
                                            """),
                                    @ExampleObject(name = "ECOCASH: EcoCash just declined this order — no new charge", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "EcoCash: You have insufficient funds to complete this transaction. Try again in 2 minutes, or pay with an InnBucks code.",
                                              "data": {
                                                "transactionId": "c4d5e6f7-8901-2345-6789-abcdef012345",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "FAILED",
                                                "stage": "DECLINED",
                                                "fundsCaptured": false,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "paymentRail": "ECOCASH",
                                                "failureReason": "You have insufficient funds to complete this transaction.",
                                                "retryAfterSeconds": 104
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "ONEMONEY / OMARI: the wallet refused at the start — nothing charged; that option is held for 2 minutes, another works at once", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "OneMoney: Insufficient balance.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "ONEMONEY / OMARI: this order's last attempt on that option was cancelled or declined moments ago — the declined attempt, nothing started", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "OneMoney: the payment didn't go through. Try again in 2 minutes, or pay another way.",
                                              "data": {
                                                "transactionId": "e2f3a4b5-6789-4abc-8def-0123456789ab",
                                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "orderType": "BOOKING",
                                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                                "status": "FAILED",
                                                "stage": "DECLINED",
                                                "fundsCaptured": false,
                                                "amountPaid": 100.00,
                                                "currency": "USD",
                                                "paymentRail": "ONEMONEY",
                                                "retryAfterSeconds": 118
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "ONEMONEY: one of Paynow's test numbers, on a host that does not allow them", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "OneMoney cannot be used with this number — please pay another way",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "PAYNOW_CARD / ONEMONEY / OMARI on a marketplace or voucher order", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "OneMoney is only available for tickets for now — please use another payment method",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "ECOCASH / ONEMONEY / OMARI with no payerPhone: the order's phone is not a Zimbabwean mobile — ask for payerPhone (a marketplace or voucher order reads \"on this order\")", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "The phone number on this booking is not a Zimbabwean mobile number. Enter the number to pay from as a Zimbabwean mobile number, like 0771234567.",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Order not found in its product service",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Unknown booking", value = """
                                            {
                                              "code": "404 NOT_FOUND",
                                              "message": "Booking not found",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Unknown marketplace order", value = """
                                            {
                                              "code": "404 NOT_FOUND",
                                              "message": "Order not found",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
                    description = "The order is not awaiting payment (already paid, cancelled or expired) "
                            + "and no replayable payment row exists; or its product service refused to "
                            + "extend the hold before anything was minted — the booking/order has lapsed, "
                            + "or can no longer be held for this rail's window. Nothing was charged: send "
                            + "the customer back to rebook / re-order. Or the event's ticket sales closed "
                            + "after the booking was made (or the event is over): nothing was charged and a "
                            + "new booking would be refused too, so do not offer to rebook",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Not payable", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "This order is not awaiting payment — it may already be paid, cancelled or expired",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Ticket sales have closed — nothing was charged, do not rebook", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "Ticket sales for this event have closed.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "The event has ended — nothing was charged", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "This event has ended, so tickets are no longer on sale.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Booking hold refused — rebook, nothing was charged", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "Your booking has expired — please create a new booking and try again",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Marketplace order hold refused", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "Your order has expired — please create a new order and try again",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Voucher order hold refused", value = """
                                            {
                                              "code": "409 CONFLICT",
                                              "message": "This voucher order has expired — please create a new order and try again",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429",
                    description = "ECOCASH: the payer's number has had 5 EcoCash payment requests in the last "
                            + "15 minutes (every spelling of the number counts). ONEMONEY / OMARI: the same "
                            + "limit, counted over OneMoney and O'mari requests together. Nothing was held or "
                            + "charged and no prompt was sent; the message says when to try again. Offer "
                            + "another payment method instead. The gateway's own per-caller 429 on "
                            + "POST /payments has an empty body.",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Too many EcoCash prompts to this number", value = """
                                            {
                                              "code": "429 TOO_MANY_REQUESTS",
                                              "message": "Too many EcoCash payment requests to this number. Try again in 12 minutes, or pay with an InnBucks code.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Too many OneMoney / O'mari requests to this number", value = """
                                            {
                                              "code": "429 TOO_MANY_REQUESTS",
                                              "message": "Too many payment requests to this number. Try again in 12 minutes, or pay another way.",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "502",
                    description = "PAYNOW_CARD / OMARI: Paynow gave no usable answer, or no page or code "
                            + "address, so there is nothing to pay with. Any Paynow option, OneMoney "
                            + "included: the start never reached Paynow (nothing was sent). Either way the "
                            + "attempt is closed and nothing was charged: POST again in a moment, or pay "
                            + "another way. (A OneMoney start that WAS sent but got no answer is never a "
                            + "502: the prompt may be on the phone, so it answers 200 and the payment is "
                            + "followed up.)",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Paynow could not be reached for a card payment", value = """
                                            {
                                              "code": "502 BAD_GATEWAY",
                                              "message": "Card payment could not be started — please try again in a moment or pay another way",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "A OneMoney start that never reached Paynow (nothing was sent)", value = """
                                            {
                                              "code": "502 BAD_GATEWAY",
                                              "message": "OneMoney could not be started — please try again in a moment or pay another way",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503",
                    description = "The product service (booking-service / marketplace-service / "
                            + "loyalty-service) could not be read, or could not extend the hold before "
                            + "anything was minted. Nothing was charged; retry the same request. Or the "
                            + "chosen Paynow option is not set up on this deployment: do not retry, offer "
                            + "another payment method",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "booking-service unreachable", value = """
                                            {
                                              "code": "503 SERVICE_UNAVAILABLE",
                                              "message": "Unable to reach booking-service to fetch the booking",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Marketplace / voucher order unreachable", value = """
                                            {
                                              "code": "503 SERVICE_UNAVAILABLE",
                                              "message": "We could not load your order right now; please try again shortly",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Booking hold could not be extended", value = """
                                            {
                                              "code": "503 SERVICE_UNAVAILABLE",
                                              "message": "We could not secure your booking right now; please try again shortly",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Marketplace / voucher order hold could not be extended", value = """
                                            {
                                              "code": "503 SERVICE_UNAVAILABLE",
                                              "message": "We could not secure your order right now; please try again shortly",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "PAYNOW_CARD / ONEMONEY / OMARI not set up on this deployment — offer another method", value = """
                                            {
                                              "code": "503 SERVICE_UNAVAILABLE",
                                              "message": "Card payment is not available on this deployment",
                                              "data": null
                                            }
                                            """)
                            }))
    })
    public ResponseEntity<ApiResult<PaymentResponse>> processPayment(
            @Valid @RequestBody PaymentRequest request
    ) {
        // Exactly one of bookingId / (orderType + orderRef); bookingId
        // implies BOOKING — the historical FE contract, unchanged.
        OrderKey key;
        try {
            key = OrderKeys.resolve(request.getBookingId(), request.getOrderType(), request.getOrderRef());
        } catch (BadRequestException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        log.info("POST /payments orderType={} orderRef={}", key.type(), key.ref());

        // "Pay from this number" (TIC-151): only a wallet rail prompts a
        // phone, so the number is checked there and ignored everywhere else.
        String payerPhone = null;
        if (request.getPayerPhone() != null && !request.getPayerPhone().isBlank()
                && request.getPaymentRail() != null
                && innbucks.paymentservice.service.PayerPhones.WALLET_RAILS.contains(request.getPaymentRail())) {
            payerPhone = innbucks.paymentservice.service.PayerPhones.canonical(request.getPayerPhone());
            if (payerPhone == null) {
                return error(HttpStatus.BAD_REQUEST, innbucks.paymentservice.service.PayerPhones.INVALID_MESSAGE);
            }
        }

        // Replay semantics: an already-paid or in-flight order returns the
        // existing payment's receipt — a double-tap must never error (the old
        // stub re-confirmed idempotently; this is the real-money equivalent).
        var existing = paymentRepository.findFirstByOrderTypeAndOrderRefAndStatusInOrderByCreatedAtDesc(
                key.type(), key.ref(), PaymentRecordService.ACTIVE_OR_SUCCEEDED);
        if (existing.isPresent()) {
            Payment p = existing.get();
            if (isOrphanedPending(p)) {
                // A PENDING row past the in-flight window with no code ever
                // recorded is a crash/outage leftover (we died between opening
                // the row and recording the generate outcome). Replaying it
                // would show the customer PROCESSING with nothing to pay —
                // forever. Close it FAILED and run a fresh attempt right here.
                log.warn("POST /payments replacing orphaned PENDING orderType={} orderRef={} paymentReference={} ageSec={}",
                        key.type(), key.ref(), p.getPaymentReference(),
                        java.time.Duration.between(p.getCreatedAt(), java.time.Instant.now()).toSeconds());
                paymentRecordService.markFailed(p.getId(), "stale_pending",
                        "Orphaned PENDING row (no code recorded) replaced by a fresh attempt on customer retry");
            } else if (p.getStatus() == Payment.PaymentStatus.TOKEN_ISSUED
                    && p.getPaymentRail() == innbucks.paymentservice.entity.PaymentRail.ZIMSWITCH_CARD
                    && p.getCheckoutId() != null) {
                // Card twin of the instant check below, with one difference:
                // before the checkout's ceiling the gateway is asked ONLY when
                // the shopper is back from ZimSwitch (the result page sends
                // the redirect's resourcePath). A read while they are still
                // on the card form kills the checkout under them, and a
                // website that re-POSTs every few seconds made exactly that
                // happen on staging. Past the ceiling any re-POST reads, so a
                // dead checkout closes and a fresh one starts here.
                boolean shopperReturned = innbucks.paymentservice.service.ZimswitchCardPaymentService
                        .isShopperReturn(request.getResourcePath(), p);
                // What the caller sent, said on every card return: a result
                // page that drops the redirect's resourcePath shows as `absent`
                // here and in payment.payments.card_return, with no browser
                // trace needed to tell.
                String resourcePathKind = request.getResourcePath() == null || request.getResourcePath().isBlank()
                        ? "absent" : shopperReturned ? "matches" : "other";
                metrics.incCardReturn(resourcePathKind);
                if ("other".equals(resourcePathKind)) {
                    log.info("POST /payments card resourcePath does not name the open checkout orderType={} "
                                    + "orderRef={} paymentReference={} — treated as a plain re-POST",
                            key.type(), key.ref(), p.getPaymentReference());
                }
                var cardCheck = zimswitchCardPaymentService.resolveOpenCheckout(
                        p, zimswitchProperties.getInstantCheckMinGap(),
                        shopperReturned
                                ? innbucks.paymentservice.service.ZimswitchCardPaymentService.ReadTrigger.SHOPPER_RETURN
                                : innbucks.paymentservice.service.ZimswitchCardPaymentService.ReadTrigger.CUSTOMER_RETRY);
                if (cardCheck == innbucks.paymentservice.service.ZimswitchCardPaymentService.CardCheckOutcome.PAID) {
                    Payment resolved = paymentRepository.findById(p.getId()).orElse(p);
                    log.info("POST /payments card instant-check PAID orderType={} orderRef={} paymentReference={} "
                                    + "resourcePath={}",
                            key.type(), key.ref(), p.getPaymentReference(), resourcePathKind);
                    return toReplayResponse(resolved, key);
                }
                if (cardCheck == innbucks.paymentservice.service.ZimswitchCardPaymentService.CardCheckOutcome.DECLINED) {
                    // The card the shopper just entered was declined, and the
                    // decline closed the attempt. Report it; starting a fresh
                    // checkout here would hide the decline behind a new form.
                    // Their next POST (another card, or another rail) starts
                    // the new attempt.
                    Payment declined = paymentRepository.findById(p.getId()).orElse(p);
                    log.info("POST /payments card declined on return orderType={} orderRef={} paymentReference={} "
                                    + "status={}",
                            key.type(), key.ref(), p.getPaymentReference(), declined.getStatus());
                    return toReplayResponse(declined, key);
                }
                if (cardCheck == innbucks.paymentservice.service.ZimswitchCardPaymentService.CardCheckOutcome.EXPIRED) {
                    // Row just went terminal (EXPIRED, slot freed) — fall
                    // through and start a FRESH attempt in this same request.
                    log.info("POST /payments card instant-check EXPIRED orderType={} orderRef={} resourcePath={} "
                                    + "— starting fresh",
                            key.type(), key.ref(), resourcePathKind);
                } else {
                    // RE-READ, do not reuse `p`. A PENDING verdict does NOT
                    // mean the row is unchanged: an echo mismatch on a PAID
                    // read parks the row IN_DOUBT and still reports PENDING
                    // (the money outcome is unknown, so it is not a PAID
                    // result). markInDoubt runs REQUIRES_NEW on its own loaded
                    // instance, so this `p` still says TOKEN_ISSUED — replaying
                    // it would answer stage=AWAITING_PAYMENT + fundsCaptured=
                    // false and re-render the card widget for a payment that
                    // may already have taken the customer's money. Both harms
                    // point the wrong way: a false "you were not charged", and
                    // an invitation to pay a second time.
                    Payment afterCheck = paymentRepository.findById(p.getId()).orElse(p);
                    log.info("POST /payments card replay after instant check orderType={} orderRef={} paymentReference={} "
                                    + "status={} resourcePath={}",
                            key.type(), key.ref(), p.getPaymentReference(), afterCheck.getStatus(), resourcePathKind);
                    return toReplayResponse(afterCheck, key);
                }
            } else if (p.getStatus() == Payment.PaymentStatus.TOKEN_ISSUED
                    && p.getPaymentRail() == innbucks.paymentservice.entity.PaymentRail.ECOCASH
                    && p.getEcocashClientCorrelator() != null) {
                // EcoCash twin of the instant checks above/below: the customer
                // just approved the prompt (or refreshed) — Query EcoCash NOW
                // instead of waiting a poll cycle. Same resolver as the poller
                // and the notify webhook, so the money rules cannot drift.
                var ecoCheck = ecocashPaymentService.resolveOpenCharge(p);
                if (ecoCheck == innbucks.paymentservice.service.EcocashPaymentService.EcocashCheckOutcome.PAID) {
                    Payment resolved = paymentRepository.findById(p.getId()).orElse(p);
                    log.info("POST /payments ecocash instant-check PAID orderType={} orderRef={} paymentReference={}",
                            key.type(), key.ref(), p.getPaymentReference());
                    return toReplayResponse(resolved, key);
                }
                if (ecoCheck == innbucks.paymentservice.service.EcocashPaymentService.EcocashCheckOutcome.EXPIRED) {
                    // Row just went terminal (FAILED/EXPIRED, slot freed) —
                    // fall through and start a FRESH charge in this request.
                    log.info("POST /payments ecocash instant-check EXPIRED orderType={} orderRef={} — starting fresh",
                            key.type(), key.ref());
                } else {
                    // Re-read, never reuse `p`: an echo mismatch on a
                    // COMPLETED read parks the row IN_DOUBT and still reports
                    // PENDING — the same mutating-and-still-PENDING hazard the
                    // card branch documents.
                    Payment afterCheck = paymentRepository.findById(p.getId()).orElse(p);
                    log.info("POST /payments ecocash replay after instant check orderType={} orderRef={} paymentReference={} status={}",
                            key.type(), key.ref(), p.getPaymentReference(), afterCheck.getStatus());
                    return toReplayResponse(afterCheck, key);
                }
            } else if (p.getStatus() == Payment.PaymentStatus.TOKEN_ISSUED
                    && p.getPaymentRail() != null && p.getPaymentRail().isPaynow()
                    && paynowPaymentService != null) {
                // Paynow twin of the instant checks: a status check (spaced by
                // paynow.check-min-gap) instead of a blind replay. Same
                // resolver as the result URL and the sweep. A start still
                // waiting for Paynow's reply is not checked: it replays "in
                // progress".
                var paynowCheck = paynowPaymentService.startInFlight(p)
                        ? innbucks.paymentservice.service.PaynowPaymentService.CheckOutcome.OPEN
                        : paynowPaymentService.resolveOpen(p,
                                innbucks.paymentservice.service.PaynowPaymentService.Trigger.CUSTOMER);
                if (paynowCheck == innbucks.paymentservice.service.PaynowPaymentService.CheckOutcome.CLOSED) {
                    // Closed unpaid just now (slot freed): fall through to the
                    // start. A prompt that lapsed starts fresh; one the customer
                    // cancelled or their wallet declined is answered by the
                    // start's decline hold with that decline, never a new prompt.
                    log.info("POST /payments paynow instant-check closed orderType={} orderRef={} — to the start",
                            key.type(), key.ref());
                } else {
                    // Re-read: a check can park the row IN_DOUBT and still
                    // answer OPEN, and PAID_LATE means another trigger closed
                    // the row before Paynow said paid: its replay is VERIFYING,
                    // "don't pay again", never a new payment.
                    Payment afterCheck = paymentRepository.findById(p.getId()).orElse(p);
                    log.info("POST /payments paynow replay orderType={} orderRef={} paymentReference={} status={}",
                            key.type(), key.ref(), p.getPaymentReference(), afterCheck.getStatus());
                    return toReplayResponse(afterCheck, key);
                }
            } else if (p.getStatus() == Payment.PaymentStatus.TOKEN_ISSUED
                    && p.getInnbucksCode() != null) {
                // Customer-triggered instant check ("I've paid" / page refresh):
                // ask InnBucks NOW instead of replaying blindly — confirmation
                // lands ~1s after the customer tells us, not a poll cycle later.
                var check = innbucksPaymentService.tryResolveOpenCode(p);
                if (check == InnbucksPaymentService.InstantCheckOutcome.PAID) {
                    Payment resolved = paymentRepository.findById(p.getId()).orElse(p);
                    log.info("POST /payments instant-check PAID orderType={} orderRef={} paymentReference={}",
                            key.type(), key.ref(), p.getPaymentReference());
                    return toReplayResponse(resolved, key);
                }
                if (check == InnbucksPaymentService.InstantCheckOutcome.EXPIRED) {
                    // Row just went terminal (EXPIRED, slot freed) — fall
                    // through and mint a FRESH code in this same request.
                    log.info("POST /payments instant-check EXPIRED orderType={} orderRef={} — minting a fresh code",
                            key.type(), key.ref());
                } else {
                    // Re-read for the same reason as the card branch above.
                    // DEFENSIVE here rather than a live bug: today
                    // tryResolveOpenCode only mutates on PAID/EXPIRED and
                    // leaves the row untouched when it reports PENDING. But
                    // that was equally true of the card rail until a
                    // mutating-and-still-PENDING path (echo mismatch → park
                    // IN_DOUBT) was added, and the failure it produces is a
                    // false "you were not charged" on a paid row. One query
                    // on a path that just made a network call is a cheap way
                    // to make the branch correct by construction.
                    Payment afterCheck = paymentRepository.findById(p.getId()).orElse(p);
                    log.info("POST /payments replay after instant check (still pending upstream) orderType={} orderRef={} paymentReference={} status={}",
                            key.type(), key.ref(), p.getPaymentReference(), afterCheck.getStatus());
                    return toReplayResponse(afterCheck, key);
                }
            } else {
                log.info("POST /payments replay orderType={} orderRef={} existing paymentReference={} status={}",
                        key.type(), key.ref(), p.getPaymentReference(), p.getStatus());
                return toReplayResponse(p, key);
            }
        }

        // Before anything new starts: the order's last Paynow card attempt, if
        // we closed it unpaid, is looked at once more (one read, at most every
        // 15 s). Paynow's page can outlive our deadline, and its update about
        // a late payment can be lost or still on its way.
        if (paynowPaymentService != null) {
            paymentRepository.findFirstByOrderTypeAndOrderRefAndPaymentRailOrderByCreatedAtDesc(
                            key.type(), key.ref(), innbucks.paymentservice.entity.PaymentRail.PAYNOW_CARD)
                    .ifPresent(paynowPaymentService::lookAgainBeforeAnswering);
        }

        // Paynow reported this order paid after we had closed the attempt (its
        // card page outlived our deadline): an operator confirms the booking by
        // hand or refunds. The order is paid for, so a new payment on ANY rail
        // would charge the customer twice. The answer is that attempt, as GET
        // gives it (stage VERIFYING, "don't pay again"), until the operator
        // has dealt with it; after a refund the customer books again.
        var paidLate = paymentRepository
                .findFirstByOrderTypeAndOrderRefAndPaynowFlaggedAtIsNotNullAndStatusInOrderByCreatedAtDesc(
                        key.type(), key.ref(), innbucks.paymentservice.service.PaynowPaymentService.CLOSED_UNPAID)
                .filter(innbucks.paymentservice.service.PaynowPaymentService::paidAfterClose);
        if (paidLate.isPresent()) {
            Payment p = paidLate.get();
            log.warn("POST /payments refused a new payment: order {} {} was paid late through Paynow "
                            + "(paymentReference={}, an operator's case) — answered with that attempt",
                    key.type(), key.ref(), p.getPaymentReference());
            return toReplayResponse(p, key);
        }

        // A return from ZimSwitch naming a checkout whose attempt has already
        // ENDED (declined, or closed unpaid at its ceiling) is answered with
        // how it ended, never with a new checkout. A result page that POSTs
        // its return twice (a reload, a double callback) would otherwise open
        // a fresh checkout and show a card form where it should show the
        // decline.
        if (request.getResourcePath() != null && !request.getResourcePath().isBlank()) {
            var closedReturn = paymentRepository.findFirstByOrderTypeAndOrderRefAndPaymentRailOrderByCreatedAtDesc(
                            key.type(), key.ref(), innbucks.paymentservice.entity.PaymentRail.ZIMSWITCH_CARD)
                    .filter(p -> TERMINAL_UNPAID.contains(p.getStatus()))
                    .filter(p -> innbucks.paymentservice.service.ZimswitchCardPaymentService
                            .isShopperReturn(request.getResourcePath(), p));
            if (closedReturn.isPresent()) {
                Payment p = closedReturn.get();
                metrics.incCardReturn("closed");
                log.info("POST /payments card return for a closed attempt orderType={} orderRef={} paymentReference={} "
                                + "status={} — answered, nothing started",
                        key.type(), key.ref(), p.getPaymentReference(), p.getStatus());
                return toReplayResponse(p, key);
            }
        }

        // The payer is the order's phone — captured at order creation (JWT or
        // guest flow), resolved from the gateway snapshot inside the service —
        // unless a wallet rail is given payerPhone above (TIC-151). The FE
        // never supplies payment credentials.
        //
        // Rail dispatch (additive contract): omitted/null = the historical
        // InnBucks 2D-code flow; ZIMSWITCH_CARD = COPYandPAY widget checkout.
        innbucks.paymentservice.entity.PaymentRail rail =
                request.getPaymentRail() != null ? request.getPaymentRail()
                        : innbucks.paymentservice.entity.PaymentRail.INNBUCKS_CODE;
        InnbucksPaymentResponse outcome;
        try {
            if (rail == innbucks.paymentservice.entity.PaymentRail.ZIMSWITCH_CARD) {
                return toCardResponse(
                        zimswitchCardPaymentService.startCheckout(key.type(), key.ref()), key);
            }
            if (rail == innbucks.paymentservice.entity.PaymentRail.ECOCASH) {
                return toEcocashResponse(
                        ecocashPaymentService.startCharge(key.type(), key.ref(), payerPhone), key);
            }
            if (rail.isPaynow()) {
                if (paynowPaymentService == null) {
                    return error(HttpStatus.SERVICE_UNAVAILABLE, "This payment method is not available on this deployment");
                }
                return toPaynowResponse(paynowPaymentService.start(rail, key.type(), key.ref(), payerPhone), key);
            }
            outcome = innbucksPaymentService.processPayment(key.type(), key.ref(), null, null);
        } catch (BookingConfirmationException e) {
            HttpStatus status = HttpStatus.resolve(e.getStatusCode());
            if (status == null) status = HttpStatus.BAD_GATEWAY;
            return error(status, e.getMessage());
        } catch (innbucks.paymentservice.service.EcocashPaymentService.EcocashDeclinedException e) {
            // EcoCash just declined this order's charge: answer with that
            // decline and its reason instead of charging (and texting) again.
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
                    ApiResult.<PaymentResponse>builder()
                            .code(HttpStatus.BAD_REQUEST.value() + " " + HttpStatus.BAD_REQUEST.name())
                            .message(e.getMessage())
                            .data(terminalResponse(e.declined(), key, e.retryAfterSeconds()))
                            .build());
        } catch (innbucks.paymentservice.service.PaynowPaymentService.PaynowDeclinedException e) {
            // The customer cancelled (or their wallet declined) this order's
            // OneMoney prompt or O'mari code moments ago: answer with that,
            // the same shape as an EcoCash decline, instead of prompting again.
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
                    ApiResult.<PaymentResponse>builder()
                            .code(HttpStatus.BAD_REQUEST.value() + " " + HttpStatus.BAD_REQUEST.name())
                            .message(e.getMessage())
                            .data(terminalResponse(e.declined(), key, e.retryAfterSeconds()))
                            .build());
        } catch (innbucks.paymentservice.service.CurrencyNotAcceptedException e) {
            // This method cannot take the order's currency (TIC-181): a 400
            // like every other 422 here, plus a code and the currency so the
            // client offers another method without reading the message.
            return currencyNotAccepted(e);
        } catch (InvalidPaymentRequestException e) {
            // 409 (already paying — race with another tap) degrades to replay.
            if (e.getStatusCode() == 409) {
                return paymentRepository.findFirstByOrderTypeAndOrderRefAndStatusInOrderByCreatedAtDesc(
                                key.type(), key.ref(), PaymentRecordService.ACTIVE_OR_SUCCEEDED)
                        .map(p -> toReplayResponse(p, key))
                        .orElseGet(() -> error(HttpStatus.CONFLICT, e.getMessage()));
            }
            HttpStatus status = HttpStatus.resolve(e.getStatusCode());
            if (status == null) status = HttpStatus.UNPROCESSABLE_ENTITY;
            // Keep the stub's error vocabulary: declines surface as 400 with
            // the human-readable reason (e.g. insufficient balance). Compare
            // by value — Framework 7 renamed 422's constant.
            if (status.value() == 422) status = HttpStatus.BAD_REQUEST;
            return error(status, e.getMessage());
        }

        return toStubShapedResponse(outcome, key);
    }

    /** Map the real-money outcome onto the stub's exact response contract. */
    private ResponseEntity<ApiResult<PaymentResponse>> toStubShapedResponse(
            InnbucksPaymentResponse outcome, OrderKey key) {
        PaymentResponse.Status status = switch (outcome.getStatus()) {
            case SUCCESS -> PaymentResponse.Status.SUCCESS;
            case PROCESSING -> PaymentResponse.Status.PROCESSING;
            case FAILED -> PaymentResponse.Status.FAILED;
        };
        if (status == PaymentResponse.Status.FAILED) {
            // Stub error vocabulary: non-200 + message, data null.
            String message = outcome.getUpstreamMessage() != null
                    ? outcome.getUpstreamMessage() : "Payment was rejected";
            return error(HttpStatus.BAD_REQUEST, message);
        }
        PaymentResponse response = PaymentResponse.builder()
                .transactionId(outcome.getPaymentId())
                .bookingId(outcome.getBookingId())
                .orderType(key.type())
                .orderRef(key.ref())
                .status(status)
                .amountPaid(outcome.getAmountPaid())
                // Currency is always the order/cell's — never client-supplied.
                .currency(outcome.getCurrency() != null ? outcome.getCurrency() : cellCurrency)
                .confirmationNumber(outcome.getConfirmationNumber())
                .processedAt(LocalDateTime.now(ZoneOffset.UTC))
                // This method serves the 2D-code rail exclusively (the card
                // branch returns via toCardResponse), so the rail is known.
                // It MUST be stated: clients branch on the rail they RECEIVE,
                // not the one they asked for, and omitting it here left the
                // DEFAULT payment path as the only response carrying no rail
                // — an FE with explicit per-rail arms renders nothing.
                .paymentRail(innbucks.paymentservice.entity.PaymentRail.INNBUCKS_CODE)
                // Fresh outcome: SUCCESS means captured + confirmed; the only
                // other value reaching here is PROCESSING with a live code
                // (FAILED returns via error() above), i.e. nothing charged yet.
                .stage(status == PaymentResponse.Status.SUCCESS
                        ? PaymentResponse.Stage.COMPLETED
                        : PaymentResponse.Stage.AWAITING_PAYMENT)
                .paymentCode(outcome.getPaymentCode())
                .paymentCodeExpiresAt(outcome.getPaymentCodeExpiresAt())
                .paymentQrCode(outcome.getPaymentQrCode())
                .build();
        String message = status == PaymentResponse.Status.SUCCESS
                ? "Payment processed successfully"
                : (outcome.getUpstreamMessage() != null ? outcome.getUpstreamMessage()
                        : "Payment received; confirmation will follow shortly");
        log.info("Payment processed transactionId={} orderType={} orderRef={} status={} confirmation={} amountPaid={}",
                response.getTransactionId(), key.type(), key.ref(), status,
                response.getConfirmationNumber(), response.getAmountPaid());
        return ResponseEntity.ok(ApiResult.ok(message, response));
    }

    /** Map a fresh card-checkout outcome onto the stub's response contract. */
    private ResponseEntity<ApiResult<PaymentResponse>> toCardResponse(
            innbucks.paymentservice.service.ZimswitchCardPaymentService.CardCheckoutOutcome outcome,
            OrderKey key) {
        if (outcome.failed()) {
            // Stub error vocabulary: non-200 + reason, data null (same as a
            // 2D-code refusal).
            String message = outcome.upstreamMessage() != null
                    ? outcome.upstreamMessage() : "Payment was rejected";
            return error(HttpStatus.BAD_REQUEST, message);
        }
        Payment p = outcome.payment();
        String noun = key.type() == OrderType.BOOKING ? "booking" : "order";
        PaymentResponse response = PaymentResponse.builder()
                .transactionId(p.getId())
                .bookingId(p.getBookingId())
                .orderType(key.type())
                .orderRef(key.ref())
                .status(PaymentResponse.Status.PROCESSING)
                .amountPaid(p.getAmount())
                .currency(p.getCurrency() != null ? p.getCurrency() : cellCurrency)
                .processedAt(LocalDateTime.now(ZoneOffset.UTC))
                .paymentRail(innbucks.paymentservice.entity.PaymentRail.ZIMSWITCH_CARD)
                // A freshly prepared checkout is always awaiting card entry —
                // preparing one moves no money.
                .stage(PaymentResponse.Stage.AWAITING_PAYMENT)
                .checkoutId(outcome.checkoutId())
                .checkoutScriptUrl(outcome.widgetScriptUrl())
                .checkoutIntegrity(outcome.checkoutIntegrity())
                .checkoutBrands(outcome.brands())
                .shopperResultUrl(outcome.shopperResultUrl())
                .checkoutExpiresAt(outcome.checkoutExpiresAt() == null ? null
                        : LocalDateTime.ofInstant(outcome.checkoutExpiresAt(), ZoneOffset.UTC))
                .build();
        log.info("Card checkout issued transactionId={} orderType={} orderRef={} checkoutId={}",
                response.getTransactionId(), key.type(), key.ref(), outcome.checkoutId());
        return ResponseEntity.ok(ApiResult.ok(
                "Enter your card details to complete your " + noun, response));
    }

    /** Map a fresh EcoCash charge outcome onto the stub's response contract. */
    private ResponseEntity<ApiResult<PaymentResponse>> toEcocashResponse(
            innbucks.paymentservice.service.EcocashPaymentService.EcocashChargeOutcome outcome,
            OrderKey key) {
        if (outcome.failed()) {
            String message = outcome.upstreamMessage() != null
                    ? outcome.upstreamMessage() : "Payment was rejected";
            return error(HttpStatus.BAD_REQUEST, message);
        }
        Payment p = outcome.payment();
        String noun = key.type() == OrderType.BOOKING ? "booking" : "order";
        PaymentResponse response = PaymentResponse.builder()
                .transactionId(p.getId())
                .bookingId(p.getBookingId())
                .orderType(key.type())
                .orderRef(key.ref())
                .status(PaymentResponse.Status.PROCESSING)
                .amountPaid(p.getAmount())
                .currency(p.getCurrency() != null ? p.getCurrency() : cellCurrency)
                .processedAt(LocalDateTime.now(ZoneOffset.UTC))
                .paymentRail(innbucks.paymentservice.entity.PaymentRail.ECOCASH)
                // The prompt is on the customer's phone — no artifact to
                // render; the deadline drives the FE's countdown.
                .stage(PaymentResponse.Stage.AWAITING_PAYMENT)
                .promptExpiresAt(outcome.promptExpiresAt() == null ? null
                        : LocalDateTime.ofInstant(outcome.promptExpiresAt(), ZoneOffset.UTC))
                .build();
        log.info("EcoCash charge issued transactionId={} orderType={} orderRef={}",
                response.getTransactionId(), key.type(), key.ref());
        return ResponseEntity.ok(ApiResult.ok(
                "Approve the payment prompt on your phone to complete your " + noun, response));
    }

    /** Map a fresh Paynow start onto the stub's response contract. */
    private ResponseEntity<ApiResult<PaymentResponse>> toPaynowResponse(
            innbucks.paymentservice.service.PaynowPaymentService.StartOutcome outcome, OrderKey key) {
        if (outcome.failed()) {
            HttpStatus status = HttpStatus.resolve(outcome.failureStatus());
            return error(status == null ? HttpStatus.BAD_REQUEST : status,
                    outcome.failureMessage() != null ? outcome.failureMessage() : "Payment was rejected");
        }
        Payment p = outcome.payment();
        innbucks.paymentservice.entity.PaymentRail rail = p.getPaymentRail();
        boolean card = rail == innbucks.paymentservice.entity.PaymentRail.PAYNOW_CARD;
        LocalDateTime expires = outcome.expiresAt() == null ? null
                : LocalDateTime.ofInstant(outcome.expiresAt(), ZoneOffset.UTC);
        PaymentResponse response = PaymentResponse.builder()
                .transactionId(p.getId())
                .bookingId(p.getBookingId())
                .orderType(key.type())
                .orderRef(key.ref())
                .status(PaymentResponse.Status.PROCESSING)
                .amountPaid(p.getAmount())
                .currency(p.getCurrency() != null ? p.getCurrency() : cellCurrency)
                .processedAt(LocalDateTime.now(ZoneOffset.UTC))
                .paymentRail(rail)
                .stage(PaymentResponse.Stage.AWAITING_PAYMENT)
                .redirectUrl(card ? outcome.redirectUrl() : null)
                .checkoutExpiresAt(card ? expires : null)
                .promptExpiresAt(card ? null : expires)
                .otpReference(outcome.otpReference())
                .build();
        log.info("Paynow payment started transactionId={} rail={} orderType={} orderRef={}",
                response.getTransactionId(), rail, key.type(), key.ref());
        return ResponseEntity.ok(ApiResult.ok(paynowAwaitingMessage(rail, key), response));
    }

    /** What a customer is told while a Paynow payment waits on them. */
    private static String paynowAwaitingMessage(innbucks.paymentservice.entity.PaymentRail rail, OrderKey key) {
        String noun = key.type() == OrderType.BOOKING ? "booking" : "order";
        return switch (rail) {
            case PAYNOW_CARD -> "Pay on the Paynow page to complete your " + noun;
            case ONEMONEY -> "Approve the OneMoney prompt on your phone to complete your " + noun;
            case OMARI -> "Enter the code O'mari sent to your phone to complete your " + noun;
            default -> "Complete the payment to complete your " + noun;
        };
    }

    private ResponseEntity<ApiResult<PaymentResponse>> toReplayResponse(Payment p, OrderKey key) {
        return ResponseEntity.ok(replayResult(p, key));
    }

    /** The replay receipt and its prose, for {@link #toReplayResponse} and the reads built on it. */
    private ApiResult<PaymentResponse> replayResult(Payment p, OrderKey key) {
        // A Paynow attempt we closed unpaid that Paynow then reported PAID
        // (the card page outlived our deadline): handed to an operator, its
        // status left as it was. On a closed row that is the only operator
        // case, so the flag means "the customer paid". Never answer it with
        // "nothing was charged; you can pay again".
        boolean paidAfterClose = innbucks.paymentservice.service.PaynowPaymentService.paidAfterClose(p);
        PaymentResponse.Status status = paidAfterClose ? PaymentResponse.Status.PROCESSING : switch (p.getStatus()) {
            case SUCCEEDED -> PaymentResponse.Status.SUCCESS;
            // Terminal unpaid attempts — read by GET /payments/{id} only.
            case FAILED, EXPIRED, REJECTED -> PaymentResponse.Status.FAILED;
            default -> PaymentResponse.Status.PROCESSING;
        };
        String noun = key.type() == OrderType.BOOKING ? "booking" : "order";
        // Only a LIVE awaiting-approval code is re-surfaced (page-refresh
        // recovery). A code past its local deadline is never advertised
        // again — the customer would scan/type a dead code; the poller
        // resolves the row (Expired upstream frees the slot within one
        // interval) and the next Pay tap mints a fresh one. Paid-but-
        // unconfirmed rows keep their code hidden too: that code is spent.
        boolean cardRow = p.getPaymentRail() == innbucks.paymentservice.entity.PaymentRail.ZIMSWITCH_CARD;
        boolean ecocashRow = p.getPaymentRail() == innbucks.paymentservice.entity.PaymentRail.ECOCASH;
        boolean paynowRow = p.getPaymentRail() != null && p.getPaymentRail().isPaynow();
        boolean paynowCard = p.getPaymentRail() == innbucks.paymentservice.entity.PaymentRail.PAYNOW_CARD;
        boolean omariRow = p.getPaymentRail() == innbucks.paymentservice.entity.PaymentRail.OMARI;
        // The InnBucks code fields belong to the code rail alone.
        boolean codeRow = !cardRow && !ecocashRow && !paynowRow;
        boolean codeStillLive = p.getCodeExpiresAt() == null
                || p.getCodeExpiresAt().isAfter(java.time.Instant.now());
        boolean hasOpenInstrument = p.getStatus() == Payment.PaymentStatus.TOKEN_ISSUED
                && codeStillLive
                && (cardRow ? p.getCheckoutId() != null
                        : ecocashRow ? p.getEcocashClientCorrelator() != null
                        : paynowCard ? p.getPaynowBrowserUrl() != null
                        : omariRow ? p.getPaynowOtpUrl() != null
                        : paynowRow ? p.getPaynowTrace() != null
                        : p.getInnbucksCode() != null);
        // Card rows re-surface the SAME open checkout (the gateway's
        // documented reuse model — reload/back-button/declined-retry all
        // re-render one checkout); code rows re-surface the live code + QR.
        // A null here means the artifacts exist but are not renderable on
        // this cell (unusable shopperResultUrl) — treat the row as NOT
        // awaiting approval so we never advertise a dead payment form.
        var cardArtifacts = cardRow && hasOpenInstrument
                ? zimswitchCardPaymentService.replayOpenCheckout(p) : null;
        boolean awaitingApproval = hasOpenInstrument && (!cardRow || cardArtifacts != null);
        // ONE derivation of the machine-readable state, reused for the prose
        // below so the two can never disagree. Ordered most-specific first;
        // the fallthrough is deliberately VERIFYING (unknown), never a
        // confident "nothing was charged" — see PaymentResponse.Stage.
        PaymentResponse.Stage stage;
        if (p.getStatus() == Payment.PaymentStatus.SUCCEEDED) {
            stage = PaymentResponse.Stage.COMPLETED;
        } else if (awaitingApproval) {
            stage = PaymentResponse.Stage.AWAITING_PAYMENT;
        } else if (cardRow && hasOpenInstrument) {
            // Live checkout we cannot render on this cell.
            stage = PaymentResponse.Stage.PAYMENT_UNAVAILABLE;
        } else if (paynowRow && paynowPaymentService != null && paynowPaymentService.startInFlight(p)) {
            // A card or O'mari start still waiting for Paynow's reply (a
            // second tap, a reload): no page or code yet, nothing expired.
            stage = PaymentResponse.Stage.IN_PROGRESS;
        } else if (p.getStatus() == Payment.PaymentStatus.TOKEN_ISSUED) {
            stage = PaymentResponse.Stage.INSTRUMENT_EXPIRED;
        } else if (p.getStatus() == Payment.PaymentStatus.COMPLETED_UNCONFIRMED) {
            // The money HAS moved — the one PROCESSING state that earns a
            // confident "payment received" screen.
            stage = PaymentResponse.Stage.PAYMENT_RECEIVED;
        } else if (p.getStatus() == Payment.PaymentStatus.PENDING) {
            // Row opened before the upstream call. No money can move on
            // either rail without customer action (code approval / card
            // entry), so "not captured" is safe here.
            stage = PaymentResponse.Stage.IN_PROGRESS;
        } else if (paidAfterClose) {
            // Money moved after we closed the attempt; an operator decides.
            stage = PaymentResponse.Stage.VERIFYING;
        } else if (p.getStatus() == Payment.PaymentStatus.FAILED) {
            // Terminal, provider said no money moved. Only GET /payments/{id}
            // and the EcoCash decline answer reach here: POST replays active
            // or successful rows only.
            stage = PaymentResponse.Stage.DECLINED;
        } else if (p.getStatus() == Payment.PaymentStatus.EXPIRED
                || p.getStatus() == Payment.PaymentStatus.REJECTED) {
            stage = PaymentResponse.Stage.LAPSED;
        } else {
            // IN_DOUBT, plus the reserved states that have no writer. Money
            // may or may not have moved; admitting that is the only honest
            // answer and the only safe one.
            stage = PaymentResponse.Stage.VERIFYING;
        }
        // A card attempt ZimSwitch declined: the decline closed it FAILED and
        // stamped it, which tells it apart from a FAILED card row that never
        // reached a card (a refused checkout prepare).
        boolean cardDeclined = cardRow
                && stage == PaymentResponse.Stage.DECLINED
                && p.getCardDeclinedAt() != null;
        PaymentResponse response = PaymentResponse.builder()
                .stage(stage)
                .transactionId(p.getId())
                .bookingId(p.getBookingId())
                .orderType(key.type())
                .orderRef(key.ref())
                .status(status)
                .amountPaid(p.getAmount())
                .currency(p.getCurrency())
                .confirmationNumber(p.getConfirmationNumber())
                .processedAt(LocalDateTime.now(ZoneOffset.UTC))
                .paymentRail(p.getPaymentRail())
                .paymentCode(codeRow && awaitingApproval ? p.getInnbucksCode() : null)
                .paymentCodeExpiresAt(codeRow && awaitingApproval && p.getCodeExpiresAt() != null
                        ? LocalDateTime.ofInstant(p.getCodeExpiresAt(), ZoneOffset.UTC) : null)
                .paymentQrCode(codeRow && awaitingApproval ? p.getCodeQrBase64() : null)
                .promptExpiresAt((ecocashRow || (paynowRow && !paynowCard)) && awaitingApproval
                        && p.getCodeExpiresAt() != null
                        ? LocalDateTime.ofInstant(p.getCodeExpiresAt(), ZoneOffset.UTC) : null)
                .redirectUrl(paynowCard && awaitingApproval ? p.getPaynowBrowserUrl() : null)
                .otpReference(omariRow && awaitingApproval ? p.getPaynowOtpReference() : null)
                .checkoutId(cardArtifacts != null ? cardArtifacts.checkoutId() : null)
                .checkoutScriptUrl(cardArtifacts != null ? cardArtifacts.widgetScriptUrl() : null)
                .checkoutIntegrity(cardArtifacts != null ? cardArtifacts.checkoutIntegrity() : null)
                .checkoutBrands(cardArtifacts != null ? cardArtifacts.brands() : null)
                .shopperResultUrl(cardArtifacts != null ? cardArtifacts.shopperResultUrl() : null)
                .checkoutExpiresAt((cardArtifacts != null || (paynowCard && awaitingApproval))
                        && p.getCodeExpiresAt() != null
                        ? LocalDateTime.ofInstant(p.getCodeExpiresAt(), ZoneOffset.UTC) : null)
                .failureReason(stage == PaymentResponse.Stage.DECLINED
                        ? (paynowRow ? innbucks.paymentservice.service.PaynowPaymentService.declineReason(p)
                                : innbucks.paymentservice.service.EcocashPaymentService.declineReason(p))
                        : null)
                .build();
        // Prose for humans, derived FROM the stage above — never the other way
        // round. Clients must branch on `stage`, never on this text: it is
        // reworded freely and will be localised.
        String message = switch (stage) {
            case COMPLETED -> "Payment processed successfully";
            case AWAITING_PAYMENT -> paynowRow
                    ? paynowAwaitingMessage(p.getPaymentRail(), key)
                    : cardRow
                    ? "Enter your card details to complete your " + noun
                    : ecocashRow
                    ? "Approve the payment prompt on your phone to complete your " + noun
                    : "Approve the payment in your InnBucks app to complete your " + noun;
            // "Expired — tap Pay again" would be a lie AND a loop here: the row
            // still holds the order's slot, so a retry returns this same state.
            // The ERROR log + card_resolution{outcome=replay_unrenderable}
            // counter are what actually get an operator to fix the config.
            case PAYMENT_UNAVAILABLE -> "Card payment is temporarily unavailable — please try again shortly "
                    + "or contact support if this persists";
            case INSTRUMENT_EXPIRED -> paynowRow
                    ? "Your previous payment expired — tap Pay again to start a new one"
                    : cardRow
                    ? "Your previous card checkout expired — tap Pay again to start a new one"
                    : ecocashRow
                    ? "Your previous payment prompt expired — tap Pay again to get a fresh one"
                    : "Your previous payment code expired — tap Pay again in a moment to get a fresh one";
            case PAYMENT_RECEIVED -> "Payment received; your " + noun + " is being confirmed";
            case IN_PROGRESS -> "Your payment is already being processed — please retry in a moment";
            case VERIFYING -> paidAfterClose
                    ? "We received your payment after this attempt had timed out. Don't pay again: support will "
                            + "confirm your " + noun + " or refund you."
                    : "Your payment is being verified — contact support if this persists";
            case DECLINED -> cardDeclined
                    ? CARD_DECLINED_MESSAGE
                    : response.getFailureReason() != null
                    ? (paynowRow ? innbucks.paymentservice.service.PaynowPaymentService.methodLabel(p.getPaymentRail())
                            : "EcoCash") + ": " + response.getFailureReason()
                    : "The payment didn't go through. Nothing was charged.";
            case LAPSED -> "The payment wasn't completed in time. Nothing was charged; you can pay again.";
        };
        return ApiResult.ok(message, response);
    }

    /**
     * The receipt of an attempt that is over (declined or lapsed), with
     * EcoCash's reason and, for an EcoCash decline still inside its hold, the
     * wait before a new EcoCash attempt is accepted.
     */
    private PaymentResponse terminalResponse(Payment p, OrderKey key, Long retryAfterSeconds) {
        PaymentResponse body = replayResult(p, key).getData();
        if (retryAfterSeconds != null) {
            body.setRetryAfterSeconds(retryAfterSeconds);
        }
        return body;
    }

    @GetMapping("/{transactionId}")
    @Operation(
            summary = "Read one payment attempt by its transactionId (no login required)",
            description = "Public, like `POST /payments`: the `transactionId` from that response is the key, a "
                    + "random UUID only the payer has. It never starts or retries a payment, so poll it as often "
                    + "as every 2–3 seconds while a payment is open. It asks a provider in one case only: a Paynow "
                    + "card attempt we closed unpaid is looked at once more (one read, at most every 15 seconds, "
                    + "for a day after the close) before it is answered, because Paynow's card page can outlive "
                    + "our deadline. A late payment found that way reads stage `VERIFYING`, \"don't pay again\", "
                    + "and `POST /payments` for that order then answers the same, on every rail.\n\n"
                    + "Use it to learn how an attempt ENDED, which polling the booking cannot tell you: stage "
                    + "`DECLINED` carries EcoCash's own reason in `failureReason` (e.g. \"You have insufficient "
                    + "funds to complete this transaction.\") and, while a new EcoCash attempt for the order is "
                    + "held back, `retryAfterSeconds`. A card ZimSwitch declined is `DECLINED` with no "
                    + "`failureReason` and the message \"Your card was declined and you weren't charged. Try "
                    + "another card or pay another way.\": the decline closed the attempt, so `POST /payments` "
                    + "for the same order starts a new card checkout or another rail at once. Stage `LAPSED` "
                    + "means the instrument ended unpaid. Every "
                    + "other stage means what it means on `POST /payments`.\n\n"
                    + "Poll this, never `POST /payments`: a POST after an attempt has ended starts a NEW payment.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "The attempt",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "EcoCash declined — insufficient funds", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "EcoCash: You have insufficient funds to complete this transaction.",
                                      "data": {
                                        "transactionId": "c4d5e6f7-8901-2345-6789-abcdef012345",
                                        "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "orderType": "BOOKING",
                                        "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "status": "FAILED",
                                        "stage": "DECLINED",
                                        "fundsCaptured": false,
                                        "amountPaid": 100.00,
                                        "currency": "USD",
                                        "paymentRail": "ECOCASH",
                                        "failureReason": "You have insufficient funds to complete this transaction.",
                                        "retryAfterSeconds": 104
                                      }
                                    }
                                    """),
                            @ExampleObject(name = "Card declined (the attempt is closed)", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Your card was declined and you weren't charged. Try another card or pay another way.",
                                      "data": {
                                        "transactionId": "f0e1d2c3-4567-890a-bcde-f01234567890",
                                        "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "orderType": "BOOKING",
                                        "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "status": "FAILED",
                                        "stage": "DECLINED",
                                        "fundsCaptured": false,
                                        "amountPaid": 100.00,
                                        "currency": "USD",
                                        "paymentRail": "ZIMSWITCH_CARD"
                                      }
                                    }
                                    """),
                            @ExampleObject(name = "EcoCash prompt still open", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Approve the payment prompt on your phone to complete your booking",
                                      "data": {
                                        "transactionId": "c4d5e6f7-8901-2345-6789-abcdef012345",
                                        "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "orderType": "BOOKING",
                                        "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "status": "PROCESSING",
                                        "stage": "AWAITING_PAYMENT",
                                        "fundsCaptured": false,
                                        "amountPaid": 100.00,
                                        "currency": "USD",
                                        "paymentRail": "ECOCASH",
                                        "promptExpiresAt": "2026-10-28T16:12:00+02:00"
                                      }
                                    }
                                    """),
                            @ExampleObject(name = "Paid", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Payment processed successfully",
                                      "data": {
                                        "transactionId": "c4d5e6f7-8901-2345-6789-abcdef012345",
                                        "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "orderType": "BOOKING",
                                        "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                        "status": "SUCCESS",
                                        "stage": "COMPLETED",
                                        "fundsCaptured": true,
                                        "amountPaid": 100.00,
                                        "currency": "USD",
                                        "confirmationNumber": "INN-20261028-941C78",
                                        "paymentRail": "ECOCASH"
                                      }
                                    }
                                    """)
                    })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "No payment has this id (or it is not a UUID)",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "404 NOT_FOUND",
                              "message": "Payment not found",
                              "data": null
                            }
                            """)))
    })
    public ResponseEntity<ApiResult<PaymentResponse>> getPayment(
            @org.springframework.web.bind.annotation.PathVariable String transactionId) {
        UUID id;
        try {
            id = UUID.fromString(transactionId);
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.NOT_FOUND, "Payment not found");
        }
        Payment p = paymentRepository.findById(id).orElse(null);
        if (p == null || p.getOrderType() == null || p.getOrderRef() == null) {
            return error(HttpStatus.NOT_FOUND, "Payment not found");
        }
        // A Paynow card attempt we closed unpaid can still be paid on Paynow's
        // page, and the return page reads this right after a late payment,
        // often before Paynow's update has reached us. Look once more (one
        // read, at most every 15 s) before saying how it ended.
        if (paynowPaymentService != null && paynowPaymentService.lookAgainBeforeAnswering(p) != null) {
            p = paymentRepository.findById(id).orElse(p);
        }
        ApiResult<PaymentResponse> answer = replayResult(p, new OrderKey(p.getOrderType(), p.getOrderRef()));
        // Each rail's own decline hold answers for its own attempts.
        Long hold = p.getPaymentRail() != null && p.getPaymentRail().isPaynow()
                ? (paynowPaymentService != null ? paynowPaymentService.declineHoldRemaining(p) : null)
                : ecocashPaymentService.declineHoldRemaining(p);
        if (hold != null) {
            answer.getData().setRetryAfterSeconds(hold);
        }
        return ResponseEntity.ok(answer);
    }

    @PostMapping("/{transactionId}/otp")
    @Operation(
            summary = "Send the code O'mari texted the customer (OMARI payments; no login required)",
            description = "For a payment started with `paymentRail=OMARI`: O'mari texts the booking's phone a code, "
                    + "the customer types it into the checkout, and this sends it on. Public like `POST /payments`: "
                    + "the `transactionId` from that response is the key.\n\n"
                    + "The answer is the payment as it now stands (the same body as `GET /payments/{transactionId}`): "
                    + "`stage` COMPLETED when the payment went through, AWAITING_PAYMENT while O'mari is still "
                    + "confirming. A code sent again for a payment that already went through answers 200 with "
                    + "that payment; O'mari is not asked again. So does an attempt we had closed that Paynow "
                    + "then reported paid: stage VERIFYING, \"don't pay again\". A wrong code is a 400 and the customer can try "
                    + "again; O'mari cancels the payment after 5 wrong codes (stage DECLINED), and a new payment "
                    + "is needed.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Code accepted",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "200 OK",
                              "message": "Payment processed successfully",
                              "data": {
                                "transactionId": "c4d5e6f7-8901-2345-6789-abcdef012345",
                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                "orderType": "BOOKING",
                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                "status": "SUCCESS",
                                "stage": "COMPLETED",
                                "fundsCaptured": true,
                                "amountPaid": 100.00,
                                "currency": "USD",
                                "confirmationNumber": "INN-20261125-941C78",
                                "paymentRail": "OMARI"
                              }
                            }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "The code was not accepted, or is not a code",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Wrong code", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "That code was not accepted. Check the SMS from O'mari and try again.",
                                      "data": null
                                    }
                                    """),
                            @ExampleObject(name = "Not digits", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Enter the code from the SMS O'mari sent you",
                                      "data": null
                                    }
                                    """)})),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "No O'mari payment has this id",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "404 NOT_FOUND",
                              "message": "Payment not found",
                              "data": null
                            }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
                    description = "The payment is over (declined, cancelled or lapsed); `data` says how it ended",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "409 CONFLICT",
                              "message": "This payment is no longer waiting for a code — start a new payment",
                              "data": {
                                "transactionId": "c4d5e6f7-8901-2345-6789-abcdef012345",
                                "bookingId": "a3b9c1d2-1234-5678-9abc-def012345678",
                                "orderType": "BOOKING",
                                "orderRef": "a3b9c1d2-1234-5678-9abc-def012345678",
                                "status": "FAILED",
                                "stage": "DECLINED",
                                "fundsCaptured": false,
                                "amountPaid": 100.00,
                                "currency": "USD",
                                "paymentRail": "OMARI"
                              }
                            }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "502",
                    description = "The code was sent but O'mari gave no usable answer, so it may have been used: "
                            + "do not ask for it again, follow the payment with GET /payments/{transactionId}",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "502 BAD_GATEWAY",
                              "message": "We could not reach O'mari. Wait a moment, then check your payment.",
                              "data": null
                            }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503",
                    description = "O'mari could not be reached, so the code was NOT sent: nothing was used. Keep the "
                            + "code box open and let the customer send the same code again in a moment",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "503 SERVICE_UNAVAILABLE",
                              "message": "We could not reach O'mari, so your code was not sent. Enter it again in a moment.",
                              "data": null
                            }
                            """)))
    })
    public ResponseEntity<ApiResult<PaymentResponse>> submitOtp(
            @org.springframework.web.bind.annotation.PathVariable String transactionId,
            @Valid @RequestBody innbucks.paymentservice.dto.PaymentOtpRequest request) {
        UUID id;
        try {
            id = UUID.fromString(transactionId);
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.NOT_FOUND, "Payment not found");
        }
        if (paynowPaymentService == null) {
            return error(HttpStatus.NOT_FOUND, "Payment not found");
        }
        var outcome = paynowPaymentService.submitOtp(id, request.getOtp());
        if (outcome.httpStatus() == 409 && outcome.payment() != null) {
            // Over (declined, cancelled or lapsed): say how it ended, so the
            // checkout branches on `stage` rather than on the prose.
            Payment over = outcome.payment();
            return ResponseEntity.status(HttpStatus.CONFLICT).body(
                    ApiResult.<PaymentResponse>builder()
                            .code(HttpStatus.CONFLICT.value() + " " + HttpStatus.CONFLICT.name())
                            .message(outcome.message())
                            .data(replayResult(over, new OrderKey(over.getOrderType(), over.getOrderRef())).getData())
                            .build());
        }
        if (outcome.httpStatus() != 200 || outcome.payment() == null) {
            HttpStatus status = HttpStatus.resolve(outcome.httpStatus());
            return error(status == null ? HttpStatus.BAD_REQUEST : status, outcome.message());
        }
        Payment p = outcome.payment();
        return ResponseEntity.ok(replayResult(p, new OrderKey(p.getOrderType(), p.getOrderRef())));
    }

    /**
     * PENDING + no code + older than the in-flight window = a crash leftover,
     * not a concurrent request (generate's read timeout is 10s; 30s is
     * comfortably past any genuine in-flight attempt). Younger PENDING rows
     * replay with an honest "being processed" so a true race never
     * double-generates.
     */
    private static boolean isOrphanedPending(Payment p) {
        return p.getStatus() == Payment.PaymentStatus.PENDING
                && p.getInnbucksCode() == null
                && p.getCreatedAt() != null
                && p.getCreatedAt().isBefore(java.time.Instant.now().minus(PENDING_REPLAY_GRACE));
    }

    // transactionIdFrom(paymentReference) was removed. It parsed a UUID out of
    // the legacy TKT-PMT-<uuid> reference, but SettlementReference has since
    // emitted TKZ-<TAG>-<12 hex> whenever a settlement tag exists (i.e. the
    // normal case) — which has no UUID in it, so the parse threw and the
    // catch returned UUID.randomUUID(). The first response therefore carried a
    // RANDOM transactionId that changed on every call and never matched the
    // replay response's (which used the ledger row id). Every path now echoes
    // the row id, which is what the field was always documented to be: a
    // stable receipt id.

    /**
     * 403 {@code data: {"errorCode": "PHONE_NOT_PROVEN"}}: the session did not
     * prove the phone it names (bot-abuse review, 2026-12-16). Like
     * {@link #currencyNotAccepted}, the data is a small map, and the cast is
     * only to the method's declared envelope type.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static <T> ResponseEntity<ApiResult<T>> phoneNotProven(String message) {
        ApiResult<java.util.Map<String, Object>> body = ApiResult.of(HttpStatus.FORBIDDEN, message,
                java.util.Map.of("errorCode", innbucks.paymentservice.security.PhoneProof.ERROR_CODE));
        return (ResponseEntity) ResponseEntity.status(HttpStatus.FORBIDDEN).body(body);
    }

    /**
     * 400 {@code data: {"errorCode": "CURRENCY_NOT_ACCEPTED", "currency": "ZWG"}}
     * (TIC-181). The data is a small map, not a {@link PaymentResponse}, so
     * nothing claims a payment exists; the cast is only to the method's
     * declared envelope type (generics are erased, Jackson writes the map).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static ResponseEntity<ApiResult<PaymentResponse>> currencyNotAccepted(
            innbucks.paymentservice.service.CurrencyNotAcceptedException e) {
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("errorCode", innbucks.paymentservice.service.CurrencyNotAcceptedException.ERROR_CODE);
        data.put("currency", e.getCurrency());
        ApiResult<java.util.Map<String, Object>> body = ApiResult.of(HttpStatus.BAD_REQUEST, e.getMessage(), data);
        return (ResponseEntity) ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    private static ResponseEntity<ApiResult<PaymentResponse>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(
                ApiResult.<PaymentResponse>builder()
                        .code(status.value() + " " + status.name())
                        .message(message)
                        .data(null)
                        .build());
    }

    @PostMapping("/shop-checkout")
    @Operation(
            summary = "Pay at a shop with points",
            description = "Authenticated endpoint. The customer spends loyalty points at a shop: " +
                    "`pointsAmount` is burned from their main wallet through loyalty-service's internal " +
                    "shop-checkout. Send `paymentMethod=POINTS` with `pointsAmount` > 0 and no `cashAmount`. " +
                    "`CASH` and `CASH_AND_POINTS` are refused with 400: this endpoint collects no money, so " +
                    "it cannot award points for cash. Points for a cash purchase are earned at the till or " +
                    "by scanning the shop's QR code.\n\n" +
                    "**The wallet is the session's phone, and only a session that PROVED its phone may " +
                    "spend from it:** the InnBucks app's sign-in (`/auth/exchange`) or an InnRewards " +
                    "phone session. Any other session (a Foundry password sign-in, shop " +
                    "staff, a business account) names a phone that was only typed, and is refused 403 " +
                    "`data.errorCode` `PHONE_NOT_PROVEN` before anything is spent."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Checkout complete",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ShopCheckoutResponse.class),
                            examples = @ExampleObject(name = "Points", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Shop checkout processed successfully",
                                      "data": {
                                        "transactionId": "f0e1d2c3-4567-890a-bcde-f01234567890",
                                        "shopId": "5b1c2d3e-4567-890a-bcde-f01234567890",
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "msisdn": "0712345678",
                                        "paymentMethod": "POINTS",
                                        "cashAmount": 0,
                                        "pointsRedeemed": 200.0000,
                                        "pointsEarned": 0,
                                        "processedAt": "2026-05-14T10:30:00",
                                        "reference": "SHOP-7c9e6679-7425-40de-944b-e07fc1f90ae7"
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Validation failure, a cash payment method, amounts inconsistent with " +
                            "paymentMethod, or loyalty-service rejected the call (inactive shop/merchant, " +
                            "insufficient balance, etc.)",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Cash not accepted", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "paymentMethod=CASH is not accepted: points for a cash purchase are earned at the till or by scanning the shop's QR code. Use paymentMethod=POINTS to pay with points.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Amounts inconsistent", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "paymentMethod=POINTS requires pointsAmount > 0 and cashAmount must be null/zero",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Loyalty rejection", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "merchant is not active; no loyalty operations will run",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "The session did not prove the phone it names. Only the InnBucks app's " +
                            "sign-in (`/auth/exchange`) or an InnRewards phone session spends points; a " +
                            "Foundry password sign-in, shop staff or a business account is refused. " +
                            "Nothing is spent.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Phone not proven", value = """
                                    {
                                      "code": "403 FORBIDDEN",
                                      "message": "Sign in to the InnBucks app to pay with points.",
                                      "data": { "errorCode": "PHONE_NOT_PROVEN" }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Shop not found in loyalty-service",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Unknown shop", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "shop not found",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503",
                    description = "loyalty-service unreachable",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Loyalty down", value = """
                                    {
                                      "code": "503 SERVICE_UNAVAILABLE",
                                      "message": "Unable to reach loyalty-service for checkout",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<ShopCheckoutResponse>> shopCheckout(
            @Valid @RequestBody ShopCheckoutRequest request,
            Authentication authentication
    ) {
        // CRITICAL: derive the customer's MSISDN from the authenticated
        // principal, NOT from request.getMsisdn(). The previous version
        // trusted the body field, letting any caller burn any other
        // customer's loyalty points by supplying their phone. JwtFilter
        // pins the JWT's `phoneNumber` claim into authentication.getName().
        // Any body-supplied msisdn is now silently ignored.
        String msisdn = (authentication == null) ? null : authentication.getName();
        if (msisdn == null || msisdn.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(
                    ApiResult.<ShopCheckoutResponse>builder()
                            .code("401 UNAUTHORIZED")
                            .message("Authenticated customer MSISDN not available")
                            .data(null)
                            .build());
        }
        // Bot-abuse review, 2026-12-16: the token's phone spends ITS points only
        // when the session proved it. user-service puts a typed, never-proven
        // phone on many tokens (shop staff, a Foundry registration, an account
        // an admin set to CUSTOMER, a password sign-in), and with one anyone
        // could spend the real phone holder's points. Refused before the
        // request is checked, logged or sent to loyalty.
        if (innbucks.paymentservice.security.PhoneProof.provenPhone(authentication) == null) {
            metrics.incPhoneProofRefused(SHOP_CHECKOUT_ENDPOINT);
            log.info("POST /payments/shop-checkout refused: the session did not prove its phone msisdn={}",
                    innbucks.paymentservice.util.MsisdnMasking.mask(msisdn));
            return phoneNotProven(POINTS_NEED_A_PROVEN_PHONE);
        }
        if (request.getMsisdn() != null && !request.getMsisdn().isBlank()
                && !request.getMsisdn().equals(msisdn)) {
            log.warn("Ignoring body-supplied msisdn on /payments/shop-checkout (token wins) " +
                    "shopId={} tokenMsisdn={} bodyMsisdn={}",
                    request.getShopId(),
                    innbucks.paymentservice.util.MsisdnMasking.mask(msisdn),
                    innbucks.paymentservice.util.MsisdnMasking.mask(request.getMsisdn()));
        }

        log.info("POST /payments/shop-checkout shopId={} msisdn={} method={} cash={} points={}",
                request.getShopId(),
                innbucks.paymentservice.util.MsisdnMasking.mask(msisdn),
                request.getPaymentMethod(),
                request.getCashAmount(), request.getPointsAmount());

        String mode = paymentModeTag(request.getPaymentMethod());
        long startNanos = System.nanoTime();

        try {
            validateAmounts(request);
        } catch (BadRequestException e) {
            // validateAmounts now throws the typed BadRequestException
            // (was IllegalArgumentException). We catch it here so the
            // metrics counter still ticks the validation_failed branch —
            // letting the exception propagate to GlobalExceptionHandler
            // would still return 400 but miss the per-mode metric. Same
            // response shape either way; the catch is for instrumentation.
            metrics.incShopCheckout("validation_failed", mode);
            metrics.shopCheckoutDuration().record(System.nanoTime() - startNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
            return ResponseEntity.badRequest().body(
                    ApiResult.<ShopCheckoutResponse>builder()
                            .code("400 BAD_REQUEST")
                            .message(e.getMessage())
                            .data(null)
                            .build());
        }

        // Server-owned reference (per-merchant idempotency on the loyalty PURCHASE
        // row). The FE/POS no longer supplies one — this mirrors the
        // TKT-SMS-<uuid> auto-fill convention used by SmsNotificationClient.
        String reference = "SHOP-" + UUID.randomUUID();

        LoyaltyServiceClient.CheckoutResult result;
        try {
            result = loyaltyServiceClient.shopCheckout(
                    request.getShopId(), msisdn,
                    request.getCashAmount(), request.getPointsAmount(),
                    reference);
        } catch (LoyaltyCheckoutException e) {
            HttpStatus status = HttpStatus.resolve(e.getStatusCode());
            if (status == null) status = HttpStatus.BAD_GATEWAY;
            // 503 = loyalty unreachable (network); anything else = loyalty
            // refused the call (bad shop, inactive merchant, insufficient balance).
            String outcome = status == HttpStatus.SERVICE_UNAVAILABLE ? "loyalty_unavailable" : "loyalty_rejected";
            metrics.incShopCheckout(outcome, mode);
            metrics.shopCheckoutDuration().record(System.nanoTime() - startNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
            log.warn("Shop checkout failed shopId={} status={} reason={}",
                    request.getShopId(), status.value(), e.getMessage());
            return ResponseEntity.status(status).body(
                    ApiResult.<ShopCheckoutResponse>builder()
                            .code(status.value() + " " + status.name())
                            .message(e.getMessage())
                            .data(null)
                            .build());
        }

        ShopCheckoutResponse response = ShopCheckoutResponse.builder()
                .transactionId(UUID.randomUUID())
                .shopId(result.shopId())
                .merchantId(result.merchantId())
                .msisdn(msisdn)
                .paymentMethod(request.getPaymentMethod())
                .cashAmount(result.cashAmount())
                .pointsRedeemed(result.pointsRedeemed())
                .pointsEarned(result.pointsEarned())
                // walletBalanceAfter is intentionally NOT propagated to the response.
                // See the ShopCheckoutResponse field comment for the rationale —
                // keeping the balance off the customer-facing API stops POS systems
                // from printing it on the receipt.
                .processedAt(LocalDateTime.now(ZoneOffset.UTC))
                .reference(reference)
                .build();

        metrics.incShopCheckout("success", mode);
        metrics.shopCheckoutDuration().record(System.nanoTime() - startNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
        // Log the post-transaction balance (from the loyalty checkout result,
        // not from the response — the field is intentionally off the response).
        // Server logs are an operational audit trail, not a customer artefact.
        log.info("Shop checkout processed transactionId={} shopId={} reference={} pointsEarned={} pointsRedeemed={} balance={}",
                response.getTransactionId(), response.getShopId(), reference,
                response.getPointsEarned(), response.getPointsRedeemed(),
                result.walletBalanceAfter());
        return ResponseEntity.ok(ApiResult.ok("Shop checkout processed successfully", response));
    }

    private static String paymentModeTag(PaymentMethod method) {
        if (method == null) return "unknown";
        return switch (method) {
            case CASH -> "cash";
            case POINTS -> "points";
            case CASH_AND_POINTS -> "mixed";
        };
    }

    /**
     * Cross-field validation between {@code paymentMethod} and the two amount
     * fields — bean validation can't express this on its own.
     *
     * <p>Only POINTS is accepted. A cash amount here is whatever the customer
     * typed: this endpoint collects nothing and no till records the sale, so
     * earning on it would credit points for money nobody saw. Points for a cash
     * sale are earned where the shop vouches for it — the till's checkout or
     * the shop's QR code. CASH and CASH_AND_POINTS stay on the enum so an older
     * client gets this 400 rather than an unreadable-body error.
     */
    private static void validateAmounts(ShopCheckoutRequest r) {
        boolean cash = r.getCashAmount() != null && r.getCashAmount().signum() > 0;
        boolean points = r.getPointsAmount() != null && r.getPointsAmount().signum() > 0;
        switch (r.getPaymentMethod()) {
            case CASH, CASH_AND_POINTS -> throw new BadRequestException(
                    "paymentMethod=" + r.getPaymentMethod() + " is not accepted: points for a cash purchase "
                            + "are earned at the till or by scanning the shop's QR code. "
                            + "Use paymentMethod=POINTS to pay with points.");
            case POINTS -> {
                if (!points || cash) {
                    throw new BadRequestException(
                            "paymentMethod=POINTS requires pointsAmount > 0 and cashAmount must be null/zero");
                }
            }
        }
    }

}
