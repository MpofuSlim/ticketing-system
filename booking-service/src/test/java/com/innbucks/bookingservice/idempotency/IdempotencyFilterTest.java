package com.innbucks.bookingservice.idempotency;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class IdempotencyFilterTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String email) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(email, null, List.of())
        );
    }

    @Test
    void replaysCachedResponse_onDuplicateKey_forSameUser() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        StoredResponse cached = new StoredResponse(
                201, "application/json", "{\"confirmation\":\"INN-123\"}".getBytes());
        when(store.get(contains("user:alice@example.com")))
                .thenReturn(Optional.of(new IdempotencyEntry.Completed(cached)));

        authenticate("alice@example.com");
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
        req.addHeader("Idempotency-Key", "abc-123");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilterInternal(req, res, chain);

        verify(chain, never()).doFilter(any(), any());
        assertEquals(201, res.getStatus());
        assertEquals("application/json", res.getContentType());
        assertEquals("{\"confirmation\":\"INN-123\"}", res.getContentAsString());
    }

    @Test
    void differentUsers_withSameKey_doNotShareCache() throws Exception {
        IdempotencyStore store = new InMemoryIdempotencyStore();
        IdempotencyFilter filter = new IdempotencyFilter(store);

        // User A makes the call first.
        authenticate("alice@example.com");
        MockHttpServletRequest reqA = new MockHttpServletRequest("POST", "/bookings");
        reqA.addHeader("Idempotency-Key", "shared-key");
        MockHttpServletResponse resA = new MockHttpServletResponse();
        filter.doFilterInternal(reqA, resA, (req, res) -> {
            HttpServletResponse http = (HttpServletResponse) res;
            http.setStatus(201);
            http.setContentType("application/json");
            http.getWriter().write("{\"owner\":\"alice\"}");
        });
        assertEquals(201, resA.getStatus());

        // User B presents the same key — must NOT see alice's cached response.
        SecurityContextHolder.clearContext();
        authenticate("bob@example.com");
        MockHttpServletRequest reqB = new MockHttpServletRequest("POST", "/bookings");
        reqB.addHeader("Idempotency-Key", "shared-key");
        MockHttpServletResponse resB = new MockHttpServletResponse();
        AtomicInteger executed = new AtomicInteger();
        filter.doFilterInternal(reqB, resB, (req, res) -> {
            executed.incrementAndGet();
            HttpServletResponse http = (HttpServletResponse) res;
            http.setStatus(201);
            http.setContentType("application/json");
            http.getWriter().write("{\"owner\":\"bob\"}");
        });

        assertEquals(1, executed.get(), "bob's request must execute fresh, not replay alice");
        assertEquals(201, resB.getStatus());
        assertEquals("{\"owner\":\"bob\"}", resB.getContentAsString());
    }

    @Test
    void guestRequests_areScopedByClientIp() throws Exception {
        IdempotencyStore store = new InMemoryIdempotencyStore();
        IdempotencyFilter filter = new IdempotencyFilter(store);

        MockHttpServletRequest reqA = new MockHttpServletRequest("POST", "/bookings");
        reqA.addHeader("X-Real-IP", "10.0.0.1");
        reqA.addHeader("Idempotency-Key", "guest-key");
        MockHttpServletResponse resA = new MockHttpServletResponse();
        filter.doFilterInternal(reqA, resA, (req, res) -> {
            HttpServletResponse http = (HttpServletResponse) res;
            http.setStatus(201);
            http.getWriter().write("{\"ip\":\"10.0.0.1\"}");
        });

        // Same key, different IP — must not replay.
        MockHttpServletRequest reqB = new MockHttpServletRequest("POST", "/bookings");
        reqB.addHeader("X-Real-IP", "10.0.0.2");
        reqB.addHeader("Idempotency-Key", "guest-key");
        MockHttpServletResponse resB = new MockHttpServletResponse();
        AtomicInteger executed = new AtomicInteger();
        filter.doFilterInternal(reqB, resB, (req, res) -> {
            executed.incrementAndGet();
            ((HttpServletResponse) res).setStatus(201);
        });

        assertEquals(1, executed.get());
    }

    @Test
    void guestsBehindTheGateway_withNoRealIp_areNeverCached_andNeverShareAScope() throws Exception {
        // TIC-172: the gateway strips X-Forwarded-For and its own address is
        // every guest's remote address, so without X-Real-IP there is no scope.
        IdempotencyStore store = mock(IdempotencyStore.class);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
        req.setRemoteAddr("10.42.0.7");
        req.addHeader("X-Forwarded-For", "203.0.113.5");
        req.addHeader("Idempotency-Key", "guest-key");
        FilterChain chain = mock(FilterChain.class);

        filter.doFilterInternal(req, new MockHttpServletResponse(), chain);

        verify(chain).doFilter(any(), any());
        verifyNoInteractions(store);
    }

    @Test
    void realIp_isALiteralOnly_andAnIpv6GuestIsScopedByItsSlash64() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.addHeader("X-Real-IP", "203.0.113.5");
        assertEquals("203.0.113.5", IdempotencyFilter.realIp(r));

        MockHttpServletRequest twice = new MockHttpServletRequest();
        twice.addHeader("X-Real-IP", "203.0.113.5");
        twice.addHeader("X-Real-IP", "203.0.113.5");
        assertEquals("203.0.113.5", IdempotencyFilter.realIp(twice));

        MockHttpServletRequest disagree = new MockHttpServletRequest();
        disagree.addHeader("X-Real-IP", "203.0.113.5, 198.51.100.7");
        assertNull(IdempotencyFilter.realIp(disagree));

        MockHttpServletRequest name = new MockHttpServletRequest();
        name.addHeader("X-Real-IP", "evil.example");
        assertNull(IdempotencyFilter.realIp(name), "never resolve a name");

        MockHttpServletRequest v6a = new MockHttpServletRequest();
        v6a.addHeader("X-Real-IP", "2001:db8:1:2::abcd");
        MockHttpServletRequest v6b = new MockHttpServletRequest();
        v6b.addHeader("X-Real-IP", "2001:db8:1:2:ffff::1");
        assertEquals("2001:db8:1:2::/64", IdempotencyFilter.realIp(v6a));
        assertEquals(IdempotencyFilter.realIp(v6a), IdempotencyFilter.realIp(v6b));
    }

    @Test
    void onlyBookingCreationAndTheBoxOffice_areCached() {
        IdempotencyFilter filter = new IdempotencyFilter(mock(IdempotencyStore.class));
        for (String path : List.of("/bookings", "/bookings/box-office")) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
            req.addHeader("Idempotency-Key", "k-1");
            assertFalse(filter.shouldNotFilter(req), path);
        }
        for (String path : List.of("/bookings/promo-codes/check", "/bookings/queue/e1",
                "/bookings/ticket-check", "/bookings/view/abc/refund", "/tickets/scan", "/bookings/")) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
            req.addHeader("Idempotency-Key", "k-1");
            assertTrue(filter.shouldNotFilter(req), path + " must not be cached");
        }
        MockHttpServletRequest put = new MockHttpServletRequest("PUT", "/bookings");
        put.addHeader("Idempotency-Key", "k-1");
        assertTrue(filter.shouldNotFilter(put));
    }

    @Test
    void aKeyThatIsTooLongOrOddlyShaped_is400_andNothingIsStoredOrRun() throws Exception {
        for (String bad : List.of("a".repeat(65), "has space", "semi;colon", "ключ")) {
            IdempotencyStore store = mock(IdempotencyStore.class);
            IdempotencyFilter filter = new IdempotencyFilter(store);
            authenticate("alice@example.com");
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
            req.addHeader("Idempotency-Key", bad);
            MockHttpServletResponse res = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilterInternal(req, res, chain);

            assertEquals(400, res.getStatus());
            assertTrue(res.getContentAsString().contains("IDEMPOTENCY_KEY_INVALID"));
            verify(chain, never()).doFilter(any(), any());
            verifyNoInteractions(store);
        }
    }

    @Test
    void cachesResponse_onFirstCallAndReplaysOnSecond() throws Exception {
        IdempotencyStore store = new InMemoryIdempotencyStore();
        IdempotencyFilter filter = new IdempotencyFilter(store);
        AtomicInteger callCount = new AtomicInteger();

        authenticate("alice@example.com");
        MockHttpServletRequest req1 = new MockHttpServletRequest("POST", "/bookings");
        req1.addHeader("Idempotency-Key", "xyz-789");
        MockHttpServletResponse res1 = new MockHttpServletResponse();
        filter.doFilterInternal(req1, res1, (req, res) -> {
            callCount.incrementAndGet();
            HttpServletResponse http = (HttpServletResponse) res;
            http.setStatus(201);
            http.setContentType("application/json");
            http.getWriter().write("{\"id\":42}");
        });
        assertEquals(1, callCount.get());
        assertEquals(201, res1.getStatus());

        MockHttpServletRequest req2 = new MockHttpServletRequest("POST", "/bookings");
        req2.addHeader("Idempotency-Key", "xyz-789");
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        filter.doFilterInternal(req2, res2, (req, res) ->
                fail("second call should have been replayed, not executed"));

        assertEquals(1, callCount.get(), "downstream should have been invoked exactly once");
        assertEquals(201, res2.getStatus());
        assertEquals("{\"id\":42}", res2.getContentAsString());
    }

    @Test
    void returns409_whenAnotherRequestWithSameKeyIsInProgress() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.of(new IdempotencyEntry.Reserved()));
        IdempotencyFilter filter = new IdempotencyFilter(store);

        authenticate("alice@example.com");
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
        req.addHeader("Idempotency-Key", "race-key");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilterInternal(req, res, chain);

        verify(chain, never()).doFilter(any(), any());
        assertEquals(409, res.getStatus());
        assertEquals("5", res.getHeader("Retry-After"));
        assertTrue(res.getContentAsString().contains("REQUEST_IN_PROGRESS"));
    }

    @Test
    void returns409_whenReservationLostBetweenGetAndTryReserve() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(false);
        IdempotencyFilter filter = new IdempotencyFilter(store);

        authenticate("alice@example.com");
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
        req.addHeader("Idempotency-Key", "race-key");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilterInternal(req, res, chain);

        verify(chain, never()).doFilter(any(), any());
        assertEquals(409, res.getStatus());
        assertTrue(res.getContentAsString().contains("REQUEST_IN_PROGRESS"));
    }

    @Test
    void doesNotCache_whenResponseIsNot2xx_andReleasesReservation() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        IdempotencyFilter filter = new IdempotencyFilter(store);

        authenticate("alice@example.com");
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
        req.addHeader("Idempotency-Key", "fail-key");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilterInternal(req, res, (request, response) -> {
            HttpServletResponse http = (HttpServletResponse) response;
            http.setStatus(400);
            http.getWriter().write("{\"error\":\"bad\"}");
        });

        verify(store, never()).put(any(), any(), anyLong());
        verify(store).release(any());
    }

    @Test
    void releasesReservation_whenDownstreamThrows() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        IdempotencyFilter filter = new IdempotencyFilter(store);

        authenticate("alice@example.com");
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
        req.addHeader("Idempotency-Key", "boom-key");
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertThrows(RuntimeException.class, () ->
                filter.doFilterInternal(req, res, (request, response) -> {
                    throw new RuntimeException("downstream blew up");
                }));

        verify(store, never()).put(any(), any(), anyLong());
        verify(store).release(any());
    }

    @Test
    void shouldNotFilter_forSafeMethodsOrMissingHeader() {
        IdempotencyFilter filter = new IdempotencyFilter(mock(IdempotencyStore.class));

        MockHttpServletRequest get = new MockHttpServletRequest("GET", "/bookings/my");
        get.addHeader("Idempotency-Key", "should-be-ignored");
        assertTrue(filter.shouldNotFilter(get), "GET must bypass idempotency");

        MockHttpServletRequest postNoHeader = new MockHttpServletRequest("POST", "/bookings");
        assertTrue(filter.shouldNotFilter(postNoHeader), "POST without header must bypass");

        MockHttpServletRequest postWithHeader = new MockHttpServletRequest("POST", "/bookings");
        postWithHeader.addHeader("Idempotency-Key", "k1");
        assertFalse(filter.shouldNotFilter(postWithHeader));
    }

    @Test
    void deliversTheRealResponse_andReleases_whenTheStoreRefusesTheCompletedWrite() throws Exception {
        // Redis at maxmemory under noeviction answers every write -OOM. The
        // booking has already committed: the caller gets its 201, and the
        // reservation is released so a retry runs instead of a 409 for 30s.
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimGuestBudget(anyLong(), anyLong(), anyLong())).thenReturn(true);
        doThrow(new org.springframework.dao.InvalidDataAccessApiUsageException(
                "OOM command not allowed when used memory > 'maxmemory'."))
                .when(store).put(any(), any(), anyLong());
        IdempotencyFilter filter = new IdempotencyFilter(store);

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
        req.addHeader("Idempotency-Key", "oom-1");
        req.addHeader("X-Real-IP", "10.0.0.9");
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertDoesNotThrow(() -> filter.doFilterInternal(req, res, (rq, rs) -> {
            HttpServletResponse http = (HttpServletResponse) rs;
            http.setStatus(201);
            http.setContentType("application/json");
            http.getWriter().write("{\"confirmation\":\"INN-9\"}");
        }));

        assertEquals(201, res.getStatus());
        assertEquals("{\"confirmation\":\"INN-9\"}", res.getContentAsString());
        verify(store).release(contains("oom-1"));
    }

    @Test
    void deliversTheRealResponse_andKeepsTheKey_whenTheCompletedWriteIsNotAnsweredInTime() throws Exception {
        // Past the command timeout Redis may still apply the write. Deleting
        // the key could remove the stored answer, and a retry would book again.
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        doThrow(new org.springframework.dao.QueryTimeoutException("Redis command timed out"))
                .when(store).put(any(), any(), anyLong());
        IdempotencyFilter filter = new IdempotencyFilter(store);

        authenticate("alice@example.com");
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings/box-office");
        req.addHeader("Idempotency-Key", "slow-1");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilterInternal(req, res, (rq, rs) -> {
            HttpServletResponse http = (HttpServletResponse) rs;
            http.setStatus(201);
            http.setContentType("application/json");
            http.getWriter().write("{\"confirmation\":\"INN-10\"}");
        });

        assertEquals(201, res.getStatus());
        assertEquals("{\"confirmation\":\"INN-10\"}", res.getContentAsString());
        verify(store, never()).release(any());
    }

    /** A super-app session: no email (so no name), CUSTOMER only, its account id in the JWT details. */
    private void authenticateAppSession(java.util.UUID userUuid) {
        var auth = new UsernamePasswordAuthenticationToken(null, null,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new com.innbucks.bookingservice.security.JwtAuthDetails(null, "+263772000111", userUuid,
                null, null, null));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    void twoAppSessionsWithNoEmail_behindTheSameGateway_doNotShareAScope() throws Exception {
        IdempotencyStore store = new InMemoryIdempotencyStore();
        IdempotencyFilter filter = new IdempotencyFilter(store);

        authenticateAppSession(java.util.UUID.randomUUID());
        MockHttpServletRequest reqA = new MockHttpServletRequest("POST", "/bookings/box-office");
        reqA.setRemoteAddr("10.0.0.1");
        reqA.addHeader("Idempotency-Key", "sale-key");
        filter.doFilterInternal(reqA, new MockHttpServletResponse(), (req, res) -> {
            HttpServletResponse http = (HttpServletResponse) res;
            http.setStatus(201);
            http.getWriter().write("{\"buyer\":\"Rufaro Moyo\"}");
        });

        // Another agent's app, same gateway address, same key: their own sale runs.
        SecurityContextHolder.clearContext();
        java.util.UUID other = java.util.UUID.randomUUID();
        authenticateAppSession(other);
        MockHttpServletRequest reqB = new MockHttpServletRequest("POST", "/bookings/box-office");
        reqB.setRemoteAddr("10.0.0.1");
        reqB.addHeader("Idempotency-Key", "sale-key");
        MockHttpServletResponse resB = new MockHttpServletResponse();
        AtomicInteger executed = new AtomicInteger();
        filter.doFilterInternal(reqB, resB, (req, res) -> {
            executed.incrementAndGet();
            ((HttpServletResponse) res).setStatus(201);
        });
        assertEquals(1, executed.get(), "another account must never replay this one's sale");

        // The same app session retrying still gets its first answer.
        MockHttpServletRequest retry = new MockHttpServletRequest("POST", "/bookings/box-office");
        retry.setRemoteAddr("10.0.0.1");
        retry.addHeader("Idempotency-Key", "sale-key");
        AtomicInteger again = new AtomicInteger();
        filter.doFilterInternal(retry, new MockHttpServletResponse(), (req, res) -> again.incrementAndGet());
        assertEquals(0, again.get());
    }

    // ---- TIC-183: guest entries are short-lived and share one byte budget ----

    private static MockHttpServletRequest guestBooking(String key) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
        req.addHeader("Idempotency-Key", key);
        req.addHeader("X-Real-IP", "198.51.100.20");
        return req;
    }

    private static FilterChain created(String body) {
        return (rq, rs) -> {
            HttpServletResponse http = (HttpServletResponse) rs;
            http.setStatus(201);
            http.setContentType("application/json");
            http.getWriter().write(body);
        };
    }

    @Test
    void aGuestsAnswer_isKeptForFifteenMinutes_andChargedToTheBudget() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimGuestBudget(anyLong(), anyLong(), anyLong())).thenReturn(true);
        IdempotencyFilter filter = new IdempotencyFilter(store);

        String body = "{\"confirmation\":\"INN-1\"}";
        filter.doFilterInternal(guestBooking("g-1"), new MockHttpServletResponse(), created(body));

        long expected = body.length() * 4L / 3 + 512;
        verify(store).claimGuestBudget(expected, IdempotencyFilter.DEFAULT_GUEST_BUDGET_BYTES,
                IdempotencyFilter.DEFAULT_GUEST_TTL_SECONDS);
        verify(store).put(contains("g-1"), any(), eq(IdempotencyFilter.DEFAULT_GUEST_TTL_SECONDS));
        verify(store, never()).release(any());
    }

    @Test
    void aSignedInCallersAnswer_isKeptADay_andNeverTouchesTheGuestBudget() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        authenticate("alice@example.com");

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/bookings");
        req.addHeader("Idempotency-Key", "u-1");
        filter.doFilterInternal(req, new MockHttpServletResponse(), created("{}"));

        verify(store).put(contains("u-1"), any(), eq(IdempotencyFilter.COMPLETED_TTL_SECONDS));
        verify(store, never()).claimGuestBudget(anyLong(), anyLong(), anyLong());
    }

    @Test
    void whenTheGuestBudgetIsFull_theAnswerIsDelivered_butNotKept() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimGuestBudget(anyLong(), anyLong(), anyLong())).thenReturn(false);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        io.micrometer.core.instrument.simple.SimpleMeterRegistry meters =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        filter.setMeterRegistry(meters);

        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilterInternal(guestBooking("g-full"), res, created("{\"confirmation\":\"INN-2\"}"));

        assertEquals(201, res.getStatus());
        assertEquals("{\"confirmation\":\"INN-2\"}", res.getContentAsString());
        verify(store, never()).put(any(), any(), anyLong());
        verify(store).release(contains("g-full"));
        assertEquals(1.0, meters.get("booking.idempotency.guest_not_cached").counter().count());
    }

    @Test
    void whenTheGuestBudgetCannotBeRead_theAnswerIsDelivered_uncached() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimGuestBudget(anyLong(), anyLong(), anyLong()))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("redis down"));
        IdempotencyFilter filter = new IdempotencyFilter(store);

        MockHttpServletResponse res = new MockHttpServletResponse();
        assertDoesNotThrow(() -> filter.doFilterInternal(guestBooking("g-down"), res, created("{}")));

        assertEquals(201, res.getStatus());
        verify(store, never()).put(any(), any(), anyLong());
        verify(store).release(contains("g-down"));
    }

    @Test
    void theGuestLimits_takeTheirConfiguredValues_andRefuseNonsense() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.get(any())).thenReturn(Optional.empty());
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimGuestBudget(anyLong(), anyLong(), anyLong())).thenReturn(true);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        filter.setGuestLimits(300, 8L * 1024 * 1024);

        filter.doFilterInternal(guestBooking("g-cfg"), new MockHttpServletResponse(), created("{}"));

        verify(store).claimGuestBudget(anyLong(), eq(8L * 1024 * 1024), eq(300L));
        verify(store).put(any(), any(), eq(300L));
        assertThrows(IllegalArgumentException.class, () -> filter.setGuestLimits(59, 8L * 1024 * 1024));
        assertThrows(IllegalArgumentException.class, () -> filter.setGuestLimits(300, 1024));
    }
}
