package innbucks.paymentservice.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import innbucks.paymentservice.client.LoyaltyServiceClient;
import innbucks.paymentservice.client.ZimswitchProperties;
import innbucks.paymentservice.config.PaymentMetrics;
import innbucks.paymentservice.dto.PaymentRequest;
import innbucks.paymentservice.entity.PaymentRail;
import innbucks.paymentservice.order.OrderType;
import innbucks.paymentservice.repository.PaymentRepository;
import innbucks.paymentservice.service.CurrencyNotAcceptedException;
import innbucks.paymentservice.service.EcocashPaymentService;
import innbucks.paymentservice.service.InnbucksPaymentService;
import innbucks.paymentservice.service.InnbucksPaymentService.InvalidPaymentRequestException;
import innbucks.paymentservice.service.PaymentRecordService;
import innbucks.paymentservice.service.PaynowPaymentService;
import innbucks.paymentservice.service.ZimswitchCardPaymentService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * TIC-181: a method that cannot take the order's currency answers
 * {@code POST /payments} with 400, a message that names ZiG (never "ZWG"), and
 * {@code data.errorCode} CURRENCY_NOT_ACCEPTED + {@code data.currency} the
 * order's ISO code, on every rail. Every other refusal keeps {@code data: null}.
 */
class CurrencyNotAcceptedResponseTest {

    private final InnbucksPaymentService innbucks = mock(InnbucksPaymentService.class);
    private final ZimswitchCardPaymentService card = mock(ZimswitchCardPaymentService.class);
    private final EcocashPaymentService ecocash = mock(EcocashPaymentService.class);
    private final PaynowPaymentService paynow = mock(PaynowPaymentService.class);
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final PaymentController controller = new PaymentController(
            mock(LoyaltyServiceClient.class), new PaymentMetrics(new SimpleMeterRegistry()),
            innbucks, card, new ZimswitchProperties(), ecocash, mock(PaymentRecordService.class), payments);
    private final ObjectMapper json = new ObjectMapper();

    {
        ReflectionTestUtils.setField(controller, "cellCurrency", "USD");
        controller.setPaynowPaymentService(paynow);
        when(payments.findFirstByOrderTypeAndOrderRefAndStatusInOrderByCreatedAtDesc(any(), anyString(), any()))
                .thenReturn(Optional.empty());
    }

    private static PaymentRequest request(UUID bookingId, PaymentRail rail) {
        PaymentRequest r = new PaymentRequest();
        r.setBookingId(bookingId);
        r.setPaymentRail(rail);
        return r;
    }

    private JsonNode body(ResponseEntity<?> response) throws Exception {
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        return json.readTree(json.writeValueAsString(response.getBody()));
    }

    private static void assertCurrencyRefusal(JsonNode body, String message, String currency) {
        assertThat(body.get("code").asText()).isEqualTo("400 BAD_REQUEST");
        assertThat(body.get("message").asText()).isEqualTo(message).doesNotContain("ZWG");
        assertThat(body.get("data").get("errorCode").asText()).isEqualTo("CURRENCY_NOT_ACCEPTED");
        assertThat(body.get("data").get("currency").asText()).isEqualTo(currency);
        assertThat(body.get("data").size()).isEqualTo(2);
    }

    @Test
    @DisplayName("InnBucks code on a ZWG booking: 400, ZiG in the words, errorCode and currency in data")
    void innbucksCode() throws Exception {
        UUID id = UUID.randomUUID();
        when(innbucks.processPayment(eq(OrderType.BOOKING), eq(id.toString()), isNull(), isNull()))
                .thenThrow(new CurrencyNotAcceptedException("InnBucks", "ZWG"));
        JsonNode body = body(controller.processPayment(request(id, null)));
        assertCurrencyRefusal(body, "InnBucks cannot take payment in ZiG — please use another payment method", "ZWG");
    }

    @Test
    @DisplayName("ZimSwitch card, EcoCash and a Paynow rail answer the same shape")
    void everyRail() throws Exception {
        UUID id = UUID.randomUUID();
        when(card.startCheckout(OrderType.BOOKING, id.toString()))
                .thenThrow(new CurrencyNotAcceptedException("Card", "zwg"));
        assertCurrencyRefusal(body(controller.processPayment(request(id, PaymentRail.ZIMSWITCH_CARD))),
                "Card cannot take payment in ZiG — please use another payment method", "ZWG");

        when(ecocash.startCharge(eq(OrderType.BOOKING), eq(id.toString()), any()))
                .thenThrow(new CurrencyNotAcceptedException("EcoCash", "ZAR"));
        assertCurrencyRefusal(body(controller.processPayment(request(id, PaymentRail.ECOCASH))),
                "EcoCash cannot take payment in ZAR — please use another payment method", "ZAR");

        when(paynow.start(eq(PaymentRail.ONEMONEY), eq(OrderType.BOOKING), eq(id.toString()), any()))
                .thenThrow(new CurrencyNotAcceptedException("OneMoney", "ZWG"));
        assertCurrencyRefusal(body(controller.processPayment(request(id, PaymentRail.ONEMONEY))),
                "OneMoney cannot take payment in ZiG — please use another payment method", "ZWG");
    }

    @Test
    @DisplayName("every other 422 keeps its shape: 400 with data null")
    void otherRefusalsUnchanged() throws Exception {
        UUID id = UUID.randomUUID();
        when(innbucks.processPayment(eq(OrderType.BOOKING), eq(id.toString()), isNull(), isNull()))
                .thenThrow(new InvalidPaymentRequestException("Booking has no positive amount; cannot request payment", 422));
        JsonNode body = body(controller.processPayment(request(id, null)));
        assertThat(body.get("data").isNull()).isTrue();
        assertThat(body.get("code").asText()).isEqualTo("400 BAD_REQUEST");
    }
}
