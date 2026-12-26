package innbucks.paymentservice.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import innbucks.paymentservice.controller.EcocashNotifyController;
import innbucks.paymentservice.controller.PaynowResultController;
import innbucks.paymentservice.exception.GlobalExceptionHandler;
import innbucks.paymentservice.idempotency.IdempotencyFilter;
import innbucks.paymentservice.idempotency.InMemoryIdempotencyStore;
import innbucks.paymentservice.repository.PaymentRepository;
import innbucks.paymentservice.service.EcocashPaymentService;
import innbucks.paymentservice.service.PaynowPaymentService;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every body has a limit before anything reads it: 64 KB on the two partner
 * webhooks, whatever content type they come with, and 1 MiB elsewhere. By the
 * declared length when there is one, counted while it is read when there is
 * not, and the same 413 either way.
 */
class RequestBodyLimitFilterTest {

    private static final int WEBHOOK = (int) RequestBodyLimitFilter.WEBHOOK_MAX_BYTES;
    private static final int ANY = (int) RequestBodyLimitFilter.MAX_BYTES;

    private final RequestBodyLimitFilter.Limit filter = new RequestBodyLimitFilter.Limit();
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final PaynowPaymentService paynow = mock(PaynowPaymentService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(
                        new EcocashNotifyController(payments, mock(EcocashPaymentService.class), new ObjectMapper()),
                        new PaynowResultController(paynow))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(filter)
                .build();
        when(paynow.onResultUpdate(any())).thenReturn(PaynowPaymentService.UpdateAck.OK);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/x-www-form-urlencoded", "text/plain", ""})
    @DisplayName("a webhook over 64 KB is 413 whatever its content type, before a byte is read")
    void aDeclaredWebhookBody_overTheLimit_is413(String contentType) throws Exception {
        for (String path : RequestBodyLimitFilter.WEBHOOK_PATHS) {
            MockHttpServletRequest request = declared(path, contentType, body(WEBHOOK + 1));
            MockHttpServletResponse response = new MockHttpServletResponse();
            AtomicReference<Object> reached = new AtomicReference<>();
            filter.doFilter(request, response, (req, res) -> reached.set(req));

            assertThat(reached.get()).as(path).isNull();
            assertThat(response.getStatus()).isEqualTo(413);
            assertThat(response.getHeader("Connection")).isEqualTo("close");
            assertThat(response.getContentAsString()).isEqualTo("{\"code\":\"413 PAYLOAD_TOO_LARGE\","
                    + "\"message\":\"The request body is too large.\","
                    + "\"data\":{\"errorCode\":\"request_too_large\",\"maxBytes\":65536}}");
        }
    }

    @Test
    @DisplayName("a webhook with no declared length is counted as it is read, and gets the same 413")
    void anUndeclaredWebhookBody_overTheLimit_is413_throughTheRealControllers() throws Exception {
        for (String path : RequestBodyLimitFilter.WEBHOOK_PATHS) {
            mvc.perform(context -> undeclared(path, "text/plain", body(WEBHOOK + 1)))
                    .andExpect(status().is(413))
                    .andExpect(jsonPath("$.code").value("413 PAYLOAD_TOO_LARGE"))
                    .andExpect(jsonPath("$.data.errorCode").value("request_too_large"))
                    .andExpect(jsonPath("$.data.maxBytes").value(WEBHOOK));
        }
        verifyNoInteractions(payments, paynow);
    }

    @Test
    @DisplayName("a real update passes untouched, declared or not")
    void aRealUpdate_reachesTheController() throws Exception {
        String update = "reference=TKZ-A-1&paynowreference=9510&amount=10.00&status=Paid&hash=AB";
        mvc.perform(context -> declared("/payments/paynow/result", "text/plain", update.getBytes()))
                .andExpect(status().isOk());
        mvc.perform(context -> undeclared("/payments/paynow/result", "text/plain", update.getBytes()))
                .andExpect(status().isOk());
        verify(paynow, org.mockito.Mockito.times(2)).onResultUpdate(update);

        mvc.perform(context -> undeclared("/payments/ecocash/notify", "application/json",
                        "{\"clientCorrelator\":\"1763385010123456\"}".getBytes()))
                .andExpect(status().isOk());
        verify(payments).findByEcocashClientCorrelator(anyString());
    }

    @Test
    void aWebhookSpeltAnotherWay_hasTheWebhooksLimit() {
        assertThat(limitFor("/payments/ecocash/notify")).isEqualTo(WEBHOOK);
        assertThat(limitFor("/payments/ecocash/%6Eotify")).isEqualTo(WEBHOOK);
        assertThat(limitFor("/payments/paynow/result;v=1")).isEqualTo(WEBHOOK);
        assertThat(limitFor("/payments")).isEqualTo(ANY);
        assertThat(limitFor("/payments/shop-checkout")).isEqualTo(ANY);
        assertThat(limitFor("/payments/paynow/results")).isEqualTo(ANY);
    }

    @Test
    void everyOtherPath_takesOneMebibyte() throws Exception {
        AtomicReference<Object> reached = new AtomicReference<>();
        MockHttpServletRequest atTheLimit = declared("/payments", "application/json", body(ANY));
        filter.doFilter(atTheLimit, new MockHttpServletResponse(), (req, res) -> reached.set(req));
        assertThat(reached.get()).isSameAs(atTheLimit);

        MockHttpServletResponse refused = new MockHttpServletResponse();
        filter.doFilter(declared("/payments", "application/json", body(ANY + 1)), refused,
                (req, res) -> reached.set(null));
        assertThat(refused.getStatus()).isEqualTo(413);
        assertThat(reached.get()).isSameAs(atTheLimit);
    }

    @Test
    @DisplayName("IdempotencyFilter, which copies the whole body, stops at the limit too")
    void theIdempotencyFiltersCopy_isBounded() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("+263772000111", null, List.of()));
        IdempotencyFilter idempotency = new IdempotencyFilter(new InMemoryIdempotencyStore());
        MockHttpServletRequest request = undeclared("/payments", "application/json", body(ANY + 1));
        request.addHeader(IdempotencyFilter.HEADER, "k-1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Object> reached = new AtomicReference<>();

        filter.doFilter(request, response,
                (req, res) -> idempotency.doFilter(req, res, (r, s) -> reached.set(r)));

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(reached.get()).isNull();
    }

    @Test
    void itRunsBeforeSpringSecurity_andAfterTheAccessLog() {
        FilterRegistrationBean<?> registration =
                new RequestBodyLimitFilter().requestBodyLimitFilterRegistration();
        assertThat(registration.getOrder()).isGreaterThan(Ordered.HIGHEST_PRECEDENCE + 10).isLessThan(-100);
        assertThat(registration.getUrlPatterns()).containsExactly("/*");
    }

    private static long limitFor(String path) {
        return RequestBodyLimitFilter.Limit.limitFor(new MockHttpServletRequest("POST", path));
    }

    private static byte[] body(int size) {
        byte[] body = new byte[size];
        Arrays.fill(body, (byte) 'a');
        return body;
    }

    private static MockHttpServletRequest declared(String path, String contentType, byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setContent(body);
        if (!contentType.isEmpty()) {
            request.setContentType(contentType);
        }
        return request;
    }

    /** A body sent without a Content-Length, as chunked requests arrive. */
    private static MockHttpServletRequest undeclared(String path, String contentType, byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path) {
            @Override
            public long getContentLengthLong() {
                return -1;
            }

            @Override
            public int getContentLength() {
                return -1;
            }

            @Override
            public ServletInputStream getInputStream() {
                return stream(body);
            }
        };
        request.setContentType(contentType);
        return request;
    }

    private static ServletInputStream stream(byte[] body) {
        ByteArrayInputStream in = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public int read() {
                return in.read();
            }

            @Override
            public int read(byte[] b, int off, int len) {
                return in.read(b, off, len);
            }

            @Override
            public boolean isFinished() {
                return in.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
            }
        };
    }
}
