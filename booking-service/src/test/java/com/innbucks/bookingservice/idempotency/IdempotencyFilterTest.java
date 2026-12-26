package com.innbucks.bookingservice.idempotency;

import com.innbucks.bookingservice.idempotency.IdempotencyStore.Budget;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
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

    /** The controller: makes the booking {@code confirmation}, or answers with the one the key made before. */
    private static FilterChain books(String confirmation, AtomicInteger made) {
        return (rq, rs) -> {
            Optional<String> earlier = KeyedRequest.madeEarlier((HttpServletRequest) rq);
            if (earlier.isEmpty()) {
                made.incrementAndGet();
                KeyedRequest.made((HttpServletRequest) rq, confirmation);
            }
            HttpServletResponse http = (HttpServletResponse) rs;
            http.setStatus(201);
            http.setContentType("application/json");
            http.getWriter().write("{\"confirmation\":\"" + earlier.orElse(confirmation) + "\"}");
        };
    }

    private static FilterChain books(String confirmation) {
        return books(confirmation, new AtomicInteger());
    }

    private static MockHttpServletRequest request(String path, String key) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
        req.addHeader("Idempotency-Key", key);
        return req;
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String email) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(email, null, List.of())
        );
    }

    /** Entries the image before this one wrote: for a day after the deploy a retry still gets them. */
    @Test
    void anAnswerKeptWhole_isStillReplayed() throws Exception {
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
    void differentUsers_withSameKey_getTheirOwnBookings() throws Exception {
        IdempotencyFilter filter = new IdempotencyFilter(new InMemoryIdempotencyStore());
        AtomicInteger made = new AtomicInteger();

        authenticate("alice@example.com");
        MockHttpServletResponse alices = new MockHttpServletResponse();
        filter.doFilterInternal(request("/bookings", "shared-key"), alices, books("INN-ALICE", made));
        assertEquals("{\"confirmation\":\"INN-ALICE\"}", alices.getContentAsString());

        // Bob presents the same key: his own booking, never hers.
        authenticate("bob@example.com");
        MockHttpServletResponse bobs = new MockHttpServletResponse();
        filter.doFilterInternal(request("/bookings", "shared-key"), bobs, books("INN-BOB", made));

        assertEquals(2, made.get());
        assertEquals("{\"confirmation\":\"INN-BOB\"}", bobs.getContentAsString());
    }

    @Test
    void guestRequests_areScopedByClientIp() throws Exception {
        IdempotencyFilter filter = new IdempotencyFilter(new InMemoryIdempotencyStore());
        AtomicInteger made = new AtomicInteger();

        for (String address : List.of("10.0.0.1", "10.0.0.2", "10.0.0.1")) {
            MockHttpServletRequest req = request("/bookings", "guest-key");
            req.addHeader("X-Real-IP", address);
            filter.doFilterInternal(req, new MockHttpServletResponse(), books("INN-1", made));
        }
        assertEquals(2, made.get(), "one for each address");
    }

    @Test
    void guestsBehindTheGateway_withNoRealIp_justBook_andNeverShareAScope() throws Exception {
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
    void onlyBookingCreationAndTheBoxOffice_takeAKey() {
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
            assertTrue(filter.shouldNotFilter(req), path + " must not take a key");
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
    void theSameKeyAgain_getsTheFirstBookingBack_andMakesNoSecondOne() throws Exception {
        IdempotencyFilter filter = new IdempotencyFilter(new InMemoryIdempotencyStore());
        AtomicInteger made = new AtomicInteger();
        authenticate("alice@example.com");

        MockHttpServletResponse first = new MockHttpServletResponse();
        filter.doFilterInternal(request("/bookings", "xyz-789"), first, books("INN-1", made));
        MockHttpServletResponse second = new MockHttpServletResponse();
        filter.doFilterInternal(request("/bookings", "xyz-789"), second, books("INN-2", made));

        assertEquals(1, made.get());
        assertEquals(201, second.getStatus());
        assertEquals("{\"confirmation\":\"INN-1\"}", first.getContentAsString());
        assertEquals(first.getContentAsString(), second.getContentAsString());
    }

    @Test
    void whatIsKept_isWhichBooking_neverTheAnswer() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimBudget(any(), anyLong(), anyLong(), anyLong())).thenReturn(true);
        authenticate("alice@example.com");

        new IdempotencyFilter(store).doFilterInternal(request("/bookings", "k-1"), new MockHttpServletResponse(),
                books("INN-20261226-4F2A9C"));

        verify(store).putMade(contains("k-1"), eq("INN-20261226-4F2A9C"), anyLong());
    }

    @Test
    void aBookingThatWasMade_isRemembered_evenWhenItsAnswerCouldNotBeWritten() throws Exception {
        IdempotencyFilter filter = new IdempotencyFilter(new InMemoryIdempotencyStore());
        AtomicInteger made = new AtomicInteger();
        authenticate("alice@example.com");

        MockHttpServletResponse failed = new MockHttpServletResponse();
        filter.doFilterInternal(request("/bookings", "k-1"), failed, (rq, rs) -> {
            books("INN-1", made).doFilter(rq, rs);
            rs.resetBuffer();
            ((HttpServletResponse) rs).setStatus(500);
        });
        assertEquals(500, failed.getStatus());

        MockHttpServletResponse retry = new MockHttpServletResponse();
        filter.doFilterInternal(request("/bookings", "k-1"), retry, books("INN-2", made));
        assertEquals(1, made.get());
        assertEquals("{\"confirmation\":\"INN-1\"}", retry.getContentAsString());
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
    void aRequestThatMadeNoBooking_givesItsKeyBack() throws Exception {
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

        verify(store, never()).putMade(any(), any(), anyLong());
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

        verify(store, never()).putMade(any(), any(), anyLong());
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
    void deliversTheRealAnswer_andGivesTheKeyBack_whenTheStoreRefusesTheWrite() throws Exception {
        // Redis at maxmemory under noeviction answers every write -OOM. The
        // booking has already committed: the caller gets its 201, and the
        // reservation is released so a retry runs instead of a 409 for 30s.
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimBudget(any(), anyLong(), anyLong(), anyLong())).thenReturn(true);
        doThrow(new org.springframework.dao.InvalidDataAccessApiUsageException(
                "OOM command not allowed when used memory > 'maxmemory'."))
                .when(store).putMade(any(), any(), anyLong());

        MockHttpServletResponse res = new MockHttpServletResponse();
        assertDoesNotThrow(() -> new IdempotencyFilter(store).doFilterInternal(guestBooking("oom-1"), res,
                books("INN-9")));

        assertEquals(201, res.getStatus());
        assertEquals("{\"confirmation\":\"INN-9\"}", res.getContentAsString());
        verify(store).release(contains("oom-1"));
    }

    @Test
    void deliversTheRealAnswer_andKeepsTheKey_whenTheWriteIsNotAnsweredInTime() throws Exception {
        // Past the command timeout Redis may still apply the write. Deleting
        // the key could remove the booking it names, and a retry would book again.
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimBudget(any(), anyLong(), anyLong(), anyLong())).thenReturn(true);
        doThrow(new org.springframework.dao.QueryTimeoutException("Redis command timed out"))
                .when(store).putMade(any(), any(), anyLong());
        authenticate("alice@example.com");

        MockHttpServletResponse res = new MockHttpServletResponse();
        new IdempotencyFilter(store).doFilterInternal(request("/bookings/box-office", "slow-1"), res,
                books("INN-10"));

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
        IdempotencyFilter filter = new IdempotencyFilter(new InMemoryIdempotencyStore());
        java.util.UUID mine = java.util.UUID.randomUUID();
        java.util.UUID others = java.util.UUID.randomUUID();
        AtomicInteger made = new AtomicInteger();

        // Another agent's app, same gateway address, same key: their own sale runs.
        for (java.util.UUID account : List.of(mine, others)) {
            authenticateAppSession(account);
            MockHttpServletRequest sale = request("/bookings/box-office", "sale-key");
            sale.setRemoteAddr("10.0.0.1");
            filter.doFilterInternal(sale, new MockHttpServletResponse(), books("INN-" + account, made));
        }
        assertEquals(2, made.get(), "another account must never get this one's sale");

        // Each app session retrying still gets its own first sale.
        authenticateAppSession(mine);
        MockHttpServletRequest retry = request("/bookings/box-office", "sale-key");
        retry.setRemoteAddr("10.0.0.1");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilterInternal(retry, res, books("INN-AGAIN", made));
        assertEquals(2, made.get());
        assertEquals("{\"confirmation\":\"INN-" + mine + "\"}", res.getContentAsString());
    }

    // ---- how long a key is remembered, and how much of Redis they may all take ----

    private static final String GUEST_KEY = "POST /bookings#ip:198.51.100.20#";
    private static final String ALICES_KEY = "POST /bookings#user:alice@example.com#";

    private static MockHttpServletRequest guestBooking(String key) {
        MockHttpServletRequest req = request("/bookings", key);
        req.addHeader("X-Real-IP", "198.51.100.20");
        return req;
    }

    /** A store whose budgets have room, except those named. */
    private static IdempotencyStore storeWithout(Budget... full) {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimBudget(any(), anyLong(), anyLong(), anyLong()))
                .thenAnswer(call -> !List.of(full).contains(call.<Budget>getArgument(0)));
        return store;
    }

    private static double count(io.micrometer.core.instrument.MeterRegistry meters, String name) {
        return meters.get(name).counter().count();
    }

    @Test
    void aGuestsKey_isRememberedForFifteenMinutes_andChargedToTheGuestsBudget() throws Exception {
        IdempotencyStore store = storeWithout();
        new IdempotencyFilter(store).doFilterInternal(guestBooking("g-1"), new MockHttpServletResponse(),
                books("INN-1"));

        verify(store).claimBudget(Budget.BRIEF, (GUEST_KEY + "g-1").length() + IdempotencyFilter.ENTRY_BYTES,
                IdempotencyFilter.DEFAULT_GUEST_BUDGET_BYTES, 900);
        verify(store).putMade(GUEST_KEY + "g-1", "INN-1", 900);
        verify(store, never()).claimBudget(eq(Budget.DAY), anyLong(), anyLong(), anyLong());
        verify(store, never()).release(any());
    }

    @Test
    void aSignedInCallersKey_isRememberedForADay_andChargedToTheDaysBudget() throws Exception {
        IdempotencyStore store = storeWithout();
        authenticate("alice@example.com");
        new IdempotencyFilter(store).doFilterInternal(request("/bookings", "u-1"), new MockHttpServletResponse(),
                books("INN-1"));

        verify(store).claimBudget(Budget.DAY, (ALICES_KEY + "u-1").length() + IdempotencyFilter.ENTRY_BYTES,
                IdempotencyFilter.DEFAULT_DAY_BUDGET_BYTES, 86_400);
        verify(store).putMade(ALICES_KEY + "u-1", "INN-1", 86_400);
        verify(store, never()).claimBudget(eq(Budget.BRIEF), anyLong(), anyLong(), anyLong());
    }

    @Test
    void whenTheDaysBudgetIsFull_aSignedInCallersKey_isRememberedAsLongAsAGuests() throws Exception {
        IdempotencyStore store = storeWithout(Budget.DAY);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        filter.setMeterRegistry(meters);
        authenticate("alice@example.com");

        filter.doFilterInternal(request("/bookings", "u-1"), new MockHttpServletResponse(), books("INN-1"));

        verify(store).putMade(ALICES_KEY + "u-1", "INN-1", 900);
        verify(store, never()).release(any());
        assertEquals(1.0, count(meters, "booking.idempotency.day_budget_full"));
        assertEquals(0.0, count(meters, "booking.idempotency.guest_not_cached"));
    }

    @Test
    void whenThereIsNoRoomLeft_theAnswerIsDelivered_andTheKeyIsGivenBack() throws Exception {
        IdempotencyStore store = storeWithout(Budget.DAY, Budget.BRIEF);
        IdempotencyFilter filter = new IdempotencyFilter(store);
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        filter.setMeterRegistry(meters);

        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilterInternal(guestBooking("g-full"), res, books("INN-2"));

        assertEquals(201, res.getStatus());
        assertEquals("{\"confirmation\":\"INN-2\"}", res.getContentAsString());
        verify(store, never()).putMade(any(), any(), anyLong());
        verify(store).release(contains("g-full"));
        assertEquals(1.0, count(meters, "booking.idempotency.guest_not_cached"));
        assertEquals(0.0, count(meters, "booking.idempotency.day_budget_full"));
    }

    @Test
    void whenNoBudgetCanBeRead_aGuestsKeyIsGivenBack_andASignedInCallersIsStillTried() throws Exception {
        IdempotencyStore store = mock(IdempotencyStore.class);
        when(store.tryReserve(any(), anyLong())).thenReturn(true);
        when(store.claimBudget(any(), anyLong(), anyLong(), anyLong()))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("redis is slow"));
        IdempotencyFilter filter = new IdempotencyFilter(store);

        MockHttpServletResponse guests = new MockHttpServletResponse();
        filter.doFilterInternal(guestBooking("g-down"), guests, books("INN-1"));
        assertEquals(201, guests.getStatus());
        verify(store, never()).putMade(any(), any(), anyLong());
        verify(store).release(contains("g-down"));

        authenticate("alice@example.com");
        filter.doFilterInternal(request("/bookings", "u-down"), new MockHttpServletResponse(), books("INN-2"));
        verify(store).putMade(ALICES_KEY + "u-down", "INN-2", 900);
    }

    @Test
    void theLimits_takeTheirConfiguredValues_andRefuseNonsense() throws Exception {
        long mb = 1024 * 1024;
        IdempotencyStore store = storeWithout();
        IdempotencyFilter filter = new IdempotencyFilter(store);
        filter.setLimits(4 * mb, 300, 8 * mb);

        filter.doFilterInternal(guestBooking("g-cfg"), new MockHttpServletResponse(), books("INN-1"));
        verify(store).claimBudget(eq(Budget.BRIEF), anyLong(), eq(8 * mb), eq(300L));
        verify(store).putMade(any(), any(), eq(300L));
        authenticate("alice@example.com");
        filter.doFilterInternal(request("/bookings", "u-cfg"), new MockHttpServletResponse(), books("INN-2"));
        verify(store).claimBudget(eq(Budget.DAY), anyLong(), eq(4 * mb), eq(86_400L));

        assertThrows(IllegalArgumentException.class, () -> filter.setLimits(1024, 300, 8 * mb));
        assertThrows(IllegalArgumentException.class, () -> filter.setLimits(4 * mb, 59, 8 * mb));
        assertThrows(IllegalArgumentException.class, () -> filter.setLimits(4 * mb, 300, 1024));
    }
}
