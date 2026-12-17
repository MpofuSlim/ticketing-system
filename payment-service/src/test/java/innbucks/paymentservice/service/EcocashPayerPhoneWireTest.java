package innbucks.paymentservice.service;

import innbucks.paymentservice.client.EcocashApiTransientException;
import innbucks.paymentservice.client.EcocashEipClient;
import innbucks.paymentservice.client.EcocashProperties;
import innbucks.paymentservice.config.PaymentMetrics;
import innbucks.paymentservice.config.PooledHttpClient;
import innbucks.paymentservice.config.PooledHttpClientProperties;
import innbucks.paymentservice.entity.Payment;
import innbucks.paymentservice.entity.PaymentRail;
import innbucks.paymentservice.order.OrderGateway;
import innbucks.paymentservice.order.OrderGatewayRegistry;
import innbucks.paymentservice.order.OrderSnapshot;
import innbucks.paymentservice.order.OrderType;
import innbucks.paymentservice.service.InnbucksPaymentService.InvalidPaymentRequestException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The payer number, end to end on the wire (batch 4 of the bot-abuse review):
 * the REAL {@link EcocashEipClient} against WireMock behind the real
 * {@link EcocashPaymentService}. An order phone that is not a Zimbabwean
 * mobile never reaches EcoCash; one typed in another spelling reaches it as
 * the one canonical number. Pure JUnit + WireMock, no Spring context.
 */
class EcocashPayerPhoneWireTest {

    private static final PooledHttpClient POOL = new PooledHttpClient(new PooledHttpClientProperties());
    private static final String CHARGE_PATH = "/payment/v1/transactions/amount";

    private static WireMockServer wireMock;

    private final PaymentRecordService records = mock(PaymentRecordService.class);
    private final OrderGatewayRegistry gateways = mock(OrderGatewayRegistry.class);

    @BeforeAll
    static void start() {
        wireMock = new WireMockServer(wireMockConfig().dynamicPort());
        wireMock.start();
    }

    @AfterAll
    static void stop() {
        if (wireMock != null) wireMock.stop();
    }

    @AfterEach
    void reset() {
        wireMock.resetAll();
    }

    private EcocashPaymentService service() {
        EcocashProperties props = new EcocashProperties();
        props.setBaseUrl(wireMock.baseUrl());
        props.setApiUsername("ecocash");
        props.setApiPassword("test-password");
        props.setMerchantCode("8003");
        props.setMerchantNumber("789111401");
        props.setMerchantPin("1234");
        props.setNotifyUrl("https://tickets.example.co.zw/foundry/payments/ecocash/notify");
        props.setConnectTimeoutMs(500);
        props.setReadTimeoutMs(2000);
        RetryRegistry retries = RetryRegistry.of(RetryConfig.custom()
                .maxAttempts(2)
                .waitDuration(Duration.ofMillis(10))
                .retryExceptions(EcocashApiTransientException.class)
                .build());
        EcocashEipClient client = new EcocashEipClient(props, new ObjectMapper(), retries,
                CircuitBreakerRegistry.ofDefaults(), POOL);
        when(records.recentEcocashCharges(any(), any()))
                .thenReturn(new PaymentRecordService.RecentCharges(0, null));
        return new EcocashPaymentService(records, client, props, gateways,
                mock(CodePaymentResolutionService.class), new PaymentMetrics(new SimpleMeterRegistry()));
    }

    private void orderWithPhone(String phone) {
        OrderGateway gateway = mock(OrderGateway.class);
        when(gateways.forType(OrderType.MARKETPLACE)).thenReturn(gateway);
        when(gateway.fetch(anyString())).thenReturn(new OrderSnapshot(
                "MKT-7Q2K9", 300, "USD", phone, "PINKRUN26", "Market order", true));
    }

    @Test
    @DisplayName("an order phone that is not a Zimbabwean mobile never reaches EcoCash")
    void badOrderPhone_nothingOnTheWire() {
        EcocashPaymentService service = service();
        wireMock.stubFor(post(urlEqualTo(CHARGE_PATH)).willReturn(okJson("{}")));
        orderWithPhone("+254712345678");

        assertThatThrownBy(() -> service.startCharge(OrderType.MARKETPLACE, "MKT-7Q2K9"))
                .isInstanceOf(InvalidPaymentRequestException.class)
                .extracting("statusCode").isEqualTo(400);

        wireMock.verify(0, postRequestedFor(urlMatching("/payment/.*")));
        wireMock.verify(0, getRequestedFor(urlMatching("/payment/.*")));
    }

    @Test
    @DisplayName("an order phone typed with spaces reaches EcoCash as the one canonical number")
    void spacedOrderPhone_sentCanonical() {
        EcocashPaymentService service = service();
        wireMock.stubFor(post(urlEqualTo(CHARGE_PATH)).willReturn(okJson("""
                {
                  "clientCorrelator": "1763385010123456",
                  "serverReferenceCode": "TEST_1701060500009",
                  "transactionOperationStatus": "PENDING SUBSCRIBER VALIDATION",
                  "paymentAmount": {
                    "totalAmountCharged": 0.0,
                    "charginginformation": { "amount": 3.00, "currency": "USD" }
                  }
                }
                """)));
        orderWithPhone(" 0777 222 093 ");
        when(records.openPendingUnderCap(any(), any(Payment.class))).thenAnswer(inv -> {
            Payment draft = inv.getArgument(1);
            draft.setId(UUID.randomUUID());
            draft.setStatus(Payment.PaymentStatus.PENDING);
            draft.setCreatedAt(Instant.now());
            return draft;
        });

        var outcome = service.startCharge(OrderType.MARKETPLACE, "MKT-7Q2K9");

        assertThat(outcome.failed()).isFalse();
        assertThat(outcome.payment().getCustomerMsisdn()).isEqualTo("+263777222093");
        assertThat(outcome.payment().getPaymentRail()).isEqualTo(PaymentRail.ECOCASH);
        assertThat(outcome.payment().getAmount()).isEqualByComparingTo(new BigDecimal("3.00"));
        wireMock.verify(1, postRequestedFor(urlEqualTo(CHARGE_PATH))
                .withRequestBody(matchingJsonPath("$.endUserId", equalTo("263777222093"))));
    }
}
