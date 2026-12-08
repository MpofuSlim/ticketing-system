package innbucks.paymentservice.idempotency;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class IdempotencyFilterTest {

    private static final String CALLER = "customer@example.com";

    @BeforeEach
    void signIn() {
        signInAs(CALLER);
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void signInAs(String name) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                name, null, AuthorityUtils.createAuthorityList("ROLE_CUSTOMER")));
    }

    /** The cache key the filter builds for the signed-in caller. */
    private static String keyFor(String path, String key) {
        return "POST " + path + "#" + IdempotencyFilter.callerScope() + "#" + key;
    }

    /** SHA-256 hex of the bytes — same algorithm the filter uses internally. */
    private static String sha256(String body) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(body.getBytes()));
    }

    private static MockHttpServletRequest postWithBody(String path, String body) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
        req.setContentType("application/json");
        req.setContent(body.getBytes());
        return req;
    }

    @Test
    void replaysCachedResponse_whenKeyAndBodyMatch() throws Exception {
        String body = "{\"shopId\":\"s1\",\"amount\":\"10.00\"}";
        IdempotencyStore store = mock(IdempotencyStore.class);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        StoredResponse cached = new StoredResponse(
                200, "application/json",
                "{\"transactionId\":\"f04f203f\"}".getBytes(),
                sha256(body));
        when(store.get(keyFor("/payments/shop-checkout", "abc-123"))).thenReturn(Optional.of(cached));

        MockHttpServletRequest req = postWithBody("/payments/shop-checkout", body);
        req.addHeader("Idempotency-Key", "abc-123");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilterInternal(req, res, chain);

        // Critical: the downstream handler must NOT run on a replay — that's
        // the whole point. Without this, a retried /payments/shop-checkout
        // would burn the customer's points twice.
        verify(chain, never()).doFilter(any(), any());
        assertEquals(200, res.getStatus());
        assertEquals("application/json", res.getContentType());
        assertEquals("{\"transactionId\":\"f04f203f\"}", res.getContentAsString());
    }

    @Test
    void returns422IdempotencyConflict_whenKeyReusedWithDifferentBody() throws Exception {
        // The Stripe-style contract: same key + different body must NOT
        // replay the cached response — that would let a careless client
        // reuse one key for "$1 transfer" and "$1000 transfer" and silently
        // get the $1 response back. 422 with errorCode=idempotency_conflict
        // matches the IdempotencyService contract.
        IdempotencyStore store = mock(IdempotencyStore.class);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        StoredResponse cached = new StoredResponse(
                200, "application/json", "{\"x\":1}".getBytes(),
                sha256("{\"amount\":\"1.00\"}"));
        when(store.get(any())).thenReturn(Optional.of(cached));

        MockHttpServletRequest req = postWithBody("/payments/shop-checkout", "{\"amount\":\"1000.00\"}");
        req.addHeader("Idempotency-Key", "abc-123");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilterInternal(req, res, chain);

        verify(chain, never()).doFilter(any(), any());
        assertEquals(422, res.getStatus());
        assertTrue(res.getContentAsString().contains("idempotency_conflict"),
                "response body must carry errorCode=idempotency_conflict; was: " + res.getContentAsString());
    }

    @Test
    void cachesResponse_onFirstCallAndReplaysOnSecond_whenBodyMatches() throws Exception {
        IdempotencyStore store = new InMemoryIdempotencyStore();
        IdempotencyFilter filter = new IdempotencyFilter(store);
        AtomicInteger callCount = new AtomicInteger();

        String body = "{\"shopId\":\"s1\"}";
        MockHttpServletRequest req1 = postWithBody("/payments/shop-checkout", body);
        req1.addHeader("Idempotency-Key", "xyz-789");
        MockHttpServletResponse res1 = new MockHttpServletResponse();

        filter.doFilterInternal(req1, res1, (request, response) -> {
            callCount.incrementAndGet();
            HttpServletResponse http = (HttpServletResponse) response;
            http.setStatus(200);
            http.setContentType("application/json");
            http.getWriter().write("{\"pointsEarned\":1300}");
        });
        assertEquals(1, callCount.get());
        assertEquals(200, res1.getStatus());

        MockHttpServletRequest req2 = postWithBody("/payments/shop-checkout", body);
        req2.addHeader("Idempotency-Key", "xyz-789");
        MockHttpServletResponse res2 = new MockHttpServletResponse();

        filter.doFilterInternal(req2, res2, (request, response) ->
                fail("second call should have been replayed, not executed"));

        assertEquals(1, callCount.get(), "downstream should have been invoked exactly once");
        assertEquals(200, res2.getStatus());
        assertEquals("{\"pointsEarned\":1300}", res2.getContentAsString());
    }

    @Test
    void doesNotCache_whenResponseIsNot2xx() throws Exception {
        // 4xx/5xx responses aren't cached — clients retrying after a transient
        // failure should be allowed to actually re-execute and (hopefully) get
        // a 2xx the second time. Caching a 400 would lock the client out.
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        IdempotencyFilter filter = new IdempotencyFilter(store);

        MockHttpServletRequest req = postWithBody("/payments/shop-checkout", "{}");
        req.addHeader("Idempotency-Key", "fail-key");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilterInternal(req, res, (request, response) -> {
            HttpServletResponse http = (HttpServletResponse) response;
            http.setStatus(400);
            http.getWriter().write("{\"error\":\"bad\"}");
        });

        verify(store, never()).put(any(), any(), anyLong());
    }

    @Test
    void shouldNotFilter_forSafeMethods() {
        IdempotencyFilter filter = new IdempotencyFilter(mock(IdempotencyStore.class));

        MockHttpServletRequest get = new MockHttpServletRequest("GET", "/payments");
        get.addHeader("Idempotency-Key", "should-be-ignored");
        assertTrue(filter.shouldNotFilter(get), "GET must bypass idempotency");
    }

    @Test
    void shouldNotFilter_bypassesOptionalPath_whenHeaderIsMissing() {
        // /payments/shop-checkout is not in REQUIRED_PATHS — a missing
        // header is still legal there (existing FE behavior). Only the
        // REQUIRED_PATHS (/payments/innbucks) require the header.
        IdempotencyFilter filter = new IdempotencyFilter(mock(IdempotencyStore.class));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/payments/shop-checkout");
        assertTrue(filter.shouldNotFilter(req),
                "optional path POST without header must bypass");
    }

    @Test
    void shouldNotFilter_runsForRequiredPath_evenWhenHeaderIsMissing() {
        // Required paths always go through the filter so the missing-header
        // case can be 400'd. shouldNotFilter must NOT short-circuit them.
        IdempotencyFilter filter = new IdempotencyFilter(mock(IdempotencyStore.class));

        for (String path : IdempotencyFilter.REQUIRED_PATHS) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
            assertFalse(filter.shouldNotFilter(req),
                    "required path " + path + " must run the filter even without the header");
        }
    }

    @Test
    void returns400_whenIdempotencyKeyMissingOnARequiredPath() throws Exception {
        IdempotencyFilter filter = new IdempotencyFilter(mock(IdempotencyStore.class));
        MockHttpServletRequest req = postWithBody("/payments/innbucks", "{}");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilterInternal(req, res, chain);

        verify(chain, never()).doFilter(any(), any());
        assertEquals(400, res.getStatus());
        assertTrue(res.getContentAsString().contains("idempotency_key_required"),
                "response must carry errorCode=idempotency_key_required");
    }

    @Test
    void theRetiredTransferAndWithdrawPaths_areNoLongerRequired() {
        assertEquals(java.util.Set.of("/payments/innbucks"), IdempotencyFilter.REQUIRED_PATHS);
    }

    @Test
    void returns400_whenIdempotencyKeyIsBlankString() throws Exception {
        // A header present-but-blank is treated the same as missing — the
        // FE shouldn't get a free pass by sending "Idempotency-Key: ".
        IdempotencyFilter filter = new IdempotencyFilter(mock(IdempotencyStore.class));
        MockHttpServletRequest req = postWithBody("/payments/innbucks", "{}");
        req.addHeader("Idempotency-Key", "   ");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilterInternal(req, res, mock(FilterChain.class));

        assertEquals(400, res.getStatus());
    }

    @Test
    void controllerCanStillReadBody_afterFilterHashesIt() throws Exception {
        // The filter wraps the request in CachedBodyHttpServletRequest so
        // its body read for SHA-256 doesn't consume the InputStream from
        // the downstream controller's @RequestBody Jackson reader. This
        // test pins that contract by asserting the body is still readable
        // from the wrapped request inside the doFilter callback.
        IdempotencyStore store = new InMemoryIdempotencyStore();
        IdempotencyFilter filter = new IdempotencyFilter(store);
        String body = "{\"accountID\":\"A000001\",\"amount\":\"10.00\"}";

        MockHttpServletRequest req = postWithBody("/payments/shop-checkout", body);
        req.addHeader("Idempotency-Key", "key-1");
        MockHttpServletResponse res = new MockHttpServletResponse();

        AtomicInteger reads = new AtomicInteger();
        filter.doFilterInternal(req, res, (request, response) -> {
            // Downstream reads the body — this would fail with empty bytes
            // if the filter had consumed the original InputStream without
            // the cached-body wrapper.
            String forwarded = new String(request.getInputStream().readAllBytes());
            assertEquals(body, forwarded);
            reads.incrementAndGet();
            HttpServletResponse http = (HttpServletResponse) response;
            http.setStatus(200);
            http.setContentType("application/json");
            http.getWriter().write("{\"ok\":true}");
        });

        assertEquals(1, reads.get());
    }

    @Test
    void deliversTheRealResponse_whenTheStoreRefusesTheWrite() throws Exception {
        // Redis at maxmemory under noeviction answers every write -OOM. The
        // payment has already been created; the customer must still get the
        // code in the response, never a 500 that hides it.
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        doThrow(new org.springframework.dao.InvalidDataAccessApiUsageException(
                "OOM command not allowed when used memory > 'maxmemory'."))
                .when(store).put(any(), any(), anyLong());
        IdempotencyFilter filter = new IdempotencyFilter(store);

        MockHttpServletRequest req = postWithBody("/payments/innbucks", "{\"orderRef\":\"BKG-1\"}");
        req.addHeader("Idempotency-Key", "oom-1");
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertDoesNotThrow(() -> filter.doFilterInternal(req, res, (rq, rs) -> {
            HttpServletResponse http = (HttpServletResponse) rs;
            http.setStatus(202);
            http.setContentType("application/json");
            http.getWriter().write("{\"paymentCode\":\"123456\"}");
        }));

        verify(store).put(eq(keyFor("/payments/innbucks", "oom-1")), any(), anyLong());
        assertEquals(202, res.getStatus());
        assertEquals("{\"paymentCode\":\"123456\"}", res.getContentAsString());
    }

    // ── TIC-169: what an anonymous caller can write ─────────────────────────

    @Test
    void partnerWebhooks_andOtherPaths_areNeverCached_whateverTheyCarry() {
        // The webhooks answer 200 to anyone: cached, each request wrote a
        // 24-hour Redis entry under a key of the caller's choosing.
        IdempotencyFilter filter = new IdempotencyFilter(mock(IdempotencyStore.class));
        for (String path : java.util.List.of("/payments/paynow/result", "/payments/ecocash/notify",
                "/payments/internal/recon/run", "/payments/0f1e2d3c/otp", "/payments/", "/payments/transfer")) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
            req.addHeader("Idempotency-Key", "k-1");
            assertTrue(filter.shouldNotFilter(req), path + " must not be cached");
        }
    }

    @Test
    void anAnonymousCaller_isNeverCached_onAnOptionalPath() {
        IdempotencyFilter filter = new IdempotencyFilter(mock(IdempotencyStore.class));
        SecurityContextHolder.clearContext();
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/payments");
        req.addHeader("Idempotency-Key", "k-1");
        assertTrue(filter.shouldNotFilter(req), "no authentication: bypass");

        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        assertTrue(filter.shouldNotFilter(req), "Spring's anonymous token: bypass");
    }

    @Test
    void aSignedInCaller_isCached_onPostPayments() throws Exception {
        IdempotencyStore store = new InMemoryIdempotencyStore();
        IdempotencyFilter filter = new IdempotencyFilter(store);
        MockHttpServletRequest req = postWithBody("/payments", "{\"bookingId\":\"b1\"}");
        req.addHeader("Idempotency-Key", "9b2f4c1e-7a1d-4c8e-9a51-0f6d2b7c3e10");
        assertFalse(filter.shouldNotFilter(req));

        filter.doFilterInternal(req, new MockHttpServletResponse(), (rq, rs) -> {
            ((HttpServletResponse) rs).setStatus(200);
            rs.getWriter().write("{\"ok\":true}");
        });
        assertTrue(store.get(keyFor("/payments", "9b2f4c1e-7a1d-4c8e-9a51-0f6d2b7c3e10")).isPresent());
    }

    @Test
    void anAnonymousCallOnARequiredPath_runsUncached() throws Exception {
        // SecurityConfig refuses it first; the filter is only a backstop.
        IdempotencyStore store = mock(IdempotencyStore.class);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        SecurityContextHolder.clearContext();
        MockHttpServletRequest req = postWithBody("/payments/innbucks", "{}");
        req.addHeader("Idempotency-Key", "k-1");
        FilterChain chain = mock(FilterChain.class);

        filter.doFilterInternal(req, new MockHttpServletResponse(), chain);

        verify(chain).doFilter(any(), any());
        verifyNoInteractions(store);
    }

    @Test
    void aKeyThatIsTooLongOrOddlyShaped_is400_andNothingIsStoredOrRun() throws Exception {
        for (String bad : java.util.List.of("a".repeat(65), "has space", "semi;colon", "x\u0000y", "ключ")) {
            IdempotencyStore store = mock(IdempotencyStore.class);
            IdempotencyFilter filter = new IdempotencyFilter(store);
            MockHttpServletRequest req = postWithBody("/payments/shop-checkout", "{}");
            req.addHeader("Idempotency-Key", bad);
            MockHttpServletResponse res = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilterInternal(req, res, chain);

            assertEquals(400, res.getStatus(), "key of length " + bad.length());
            assertTrue(res.getContentAsString().contains("idempotency_key_invalid"));
            verify(chain, never()).doFilter(any(), any());
            verifyNoInteractions(store);
        }
    }

    @Test
    void aKeyOf64Characters_isAccepted() {
        assertTrue(IdempotencyFilter.KEY_SHAPE.matcher("a".repeat(64)).matches());
        assertTrue(IdempotencyFilter.KEY_SHAPE.matcher("9b2f4c1e-7a1d-4c8e-9a51-0f6d2b7c3e10").matches());
    }

    @Test
    void oneCallersKey_neverReplaysAnotherCallersResponse() throws Exception {
        IdempotencyStore store = new InMemoryIdempotencyStore();
        IdempotencyFilter filter = new IdempotencyFilter(store);
        String body = "{\"shopId\":\"s1\"}";

        MockHttpServletRequest first = postWithBody("/payments/shop-checkout", body);
        first.addHeader("Idempotency-Key", "same-key");
        filter.doFilterInternal(first, new MockHttpServletResponse(), (rq, rs) -> {
            ((HttpServletResponse) rs).setStatus(200);
            rs.getWriter().write("{\"owner\":\"first\"}");
        });

        signInAs("someone-else@example.com");
        AtomicInteger ran = new AtomicInteger();
        MockHttpServletRequest second = postWithBody("/payments/shop-checkout", body);
        second.addHeader("Idempotency-Key", "same-key");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilterInternal(second, res, (rq, rs) -> {
            ran.incrementAndGet();
            ((HttpServletResponse) rs).setStatus(200);
            rs.getWriter().write("{\"owner\":\"second\"}");
        });

        assertEquals(1, ran.get(), "the second caller's request must run, not replay the first's");
        assertEquals("{\"owner\":\"second\"}", res.getContentAsString());
    }

    @Test
    void theCallerScope_namesNoEmailOrPhone() {
        String scope = IdempotencyFilter.callerScope();
        assertNotNull(scope);
        assertFalse(scope.contains("@") || scope.contains("customer"), scope);
        assertEquals(25, scope.length());
    }
}
