package com.innbucks.userservice.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

class JwtUtilTest {

    private JwtUtil jwtUtil;

    @BeforeEach
    void setUp() {
        jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "secret", "test-test-test-test-test-test-test-test");
        ReflectionTestUtils.setField(jwtUtil, "expiration", 3_600_000L);
        ReflectionTestUtils.setField(jwtUtil, "refreshExpiration", 86_400_000L);
    }

    @Test
    void generateToken_embedsSubjectAndRoleClaim() {
        String token = jwtUtil.generateToken("user@example.com", "EVENT_ORGANIZER", 4, true);

        assertNotNull(token);
        assertEquals("user@example.com", jwtUtil.extractEmail(token));
        assertTrue(jwtUtil.extractRoles(token).contains("EVENT_ORGANIZER"));
        assertEquals(4, jwtUtil.extractTier(token));
        assertEquals(Boolean.TRUE, jwtUtil.extractVerified(token));
    }

    @Test
    void generateToken_embedsTierAndVerifiedForCustomer() {
        String token = jwtUtil.generateToken("c@example.com", "CUSTOMER", 2, false);

        assertEquals(2, jwtUtil.extractTier(token));
        assertEquals(Boolean.FALSE, jwtUtil.extractVerified(token));
    }

    @Test
    void isTokenValid_returnsTrueForTokenIssuedByUs() {
        String token = jwtUtil.generateToken("user@example.com", "CUSTOMER", 1, false);
        assertTrue(jwtUtil.isTokenValid(token));
    }

    @Test
    void theLargestTokenWeMint_hasOneSpelling_andFitsTheLengthLimit() {
        // A SUPER_ADMIN's token spells out every permission (the wildcard is
        // expanded at mint) and carries every scope claim: the one-spelling rule
        // (fleet-contracts/jwt-verification.json, version 2) must never refuse it.
        String token = jwtUtil.generateToken("platform.owner.with.a.long.address@innbucks.co.zw",
                java.util.List.of("SUPER_ADMIN", "EVENT_ORGANIZER", "MERCHANT_ADMIN", "CUSTOMER"),
                PermissionCatalog.concrete(), java.util.List.of("ticketing", "loyalty", "marketplace"),
                4, true, "+263771234567", java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
                "Tawanda", "Middle", "Mpofu", 42L, "ZW", java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
                false, null, "ZW", false);

        assertTrue(JwtUtil.hasOneSpelling(token));
        assertTrue(token.length() < JwtUtil.MAX_TOKEN_LENGTH / 2, "length " + token.length());
        assertTrue(jwtUtil.isTokenValid(token));
        assertTrue(jwtUtil.isTokenValid(jwtUtil.generateRefreshToken("user@example.com")));
    }

    @Test
    void oneTokenHasOneSpelling_suffixesAndOtherSpellingsAreRefused() {
        String token = jwtUtil.generateToken("user@example.com", "CUSTOMER", 1, false);
        for (String other : new String[]{token + "~", token + "=", token + "==", token + "+/", token + ".",
                token + " ", " " + token, token.replace('.', ',')}) {
            assertFalse(jwtUtil.isTokenValid(other), other.substring(Math.max(0, other.length() - 3)));
        }
    }

    @Test
    void isTokenValid_returnsFalseForGarbage() {
        assertFalse(jwtUtil.isTokenValid("not-a-jwt"));
    }

    @Test
    void isTokenValid_returnsFalseForTokenSignedWithDifferentSecret() {
        JwtUtil other = new JwtUtil();
        ReflectionTestUtils.setField(other, "secret", "different-secret-different-secret-xxx");
        ReflectionTestUtils.setField(other, "expiration", 3_600_000L);
        String foreignToken = other.generateToken("user@example.com", "EVENT_ORGANIZER", 4, true);

        assertFalse(jwtUtil.isTokenValid(foreignToken));
    }

    @Test
    void isTokenValid_returnsFalseForExpiredToken() {
        ReflectionTestUtils.setField(jwtUtil, "expiration", -1_000L);
        String expired = jwtUtil.generateToken("user@example.com", "EVENT_ORGANIZER", 4, true);

        assertFalse(jwtUtil.isTokenValid(expired));
    }

    @Test
    void generateRefreshToken_marksTypeAndExposesSubject() {
        String refresh = jwtUtil.generateRefreshToken("user@example.com");

        assertNotNull(refresh);
        assertTrue(jwtUtil.isTokenValid(refresh));
        assertTrue(jwtUtil.isRefreshToken(refresh));
        assertEquals(JwtUtil.TOKEN_TYPE_REFRESH, jwtUtil.extractType(refresh));
        assertEquals("user@example.com", jwtUtil.extractEmail(refresh));
        // Refresh tokens are claim-light — roles are not embedded.
        assertTrue(jwtUtil.extractRoles(refresh).isEmpty());
    }

    @Test
    void accessToken_isNotMarkedAsRefresh() {
        String access = jwtUtil.generateToken("user@example.com", "CUSTOMER", 2, false);
        assertFalse(jwtUtil.isRefreshToken(access));
        assertNull(jwtUtil.extractType(access));
    }

    @Test
    void extractTokenVersion_roundTripsThroughThe12ArgOverload() {
        String token = jwtUtil.generateToken("u@example.com", java.util.List.of("CUSTOMER"),
                java.util.List.of(), 2, true, "0777000000",
                null, null, null, null, null, 42L);

        assertEquals(42L, jwtUtil.extractTokenVersion(token),
                "the 12-arg generateToken must stamp tokenVersion onto the JWT so " +
                        "JwtFilter can compare it to users.token_version");
    }

    @Test
    void extractTokenVersion_returnsZeroForLegacyTokensThatDontCarryTheClaim() {
        // The shorter overloads default tokenVersion to 0 via the legacy
        // 11-arg adapter. JwtFilter then compares 0 to users.token_version
        // (column defaults to 0), so freshly-migrated users still pass the
        // first request — they're invalidated only on the next login.
        String legacy = jwtUtil.generateToken("u@example.com", "CUSTOMER", 2, true);
        assertEquals(0L, jwtUtil.extractTokenVersion(legacy));
    }

    @Test
    void generateToken_stampsHomeCountryFromMsisdn() {
        // Step 1 of the multi-cell roadmap: every token minted with a
        // recognised MSISDN carries an ISO 3166-1 alpha-2 routing key. ZW
        // for +263, KE for +254 — the eventual edge will read this to send
        // each customer to their home cell.
        String zw = jwtUtil.generateToken("zw@example.com", "CUSTOMER", 2, true, "+263782606983");
        assertEquals("ZW", jwtUtil.extractHomeCountry(zw));

        String ke = jwtUtil.generateToken("ke@example.com", "CUSTOMER", 2, true, "+254712345678");
        assertEquals("KE", jwtUtil.extractHomeCountry(ke));
    }

    @Test
    void generateToken_omitsHomeCountryWhenPhoneIsAbsent() {
        // Staff / admin tokens authenticate by email, not phone, so they
        // have no MSISDN to derive from. The claim is omitted (null) — the
        // resolver never invents a default cell.
        String staff = jwtUtil.generateToken("admin@example.com", "SUPER_ADMIN", 4, true);
        assertNull(jwtUtil.extractHomeCountry(staff));
    }

    @Test
    void generateToken_omitsHomeCountryForUnknownPrefix() {
        // A customer registered with a phone outside the InnBucks markets
        // (here +1, North America) must NOT get a guessed homeCountry —
        // routing them to a wrong cell would be worse than routing nowhere.
        String foreign = jwtUtil.generateToken("foreign@example.com", "CUSTOMER", 2, true, "+15551234567");
        assertNull(jwtUtil.extractHomeCountry(foreign));
    }

    private String mint(String phone, String storedHomeCountry) {
        return jwtUtil.generateToken("till@gaap.co.za", java.util.List.of("SHOP_USER"), java.util.List.of(),
                java.util.List.of("loyalty"), 0, true, phone,
                java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), null, null, null, 1L, null,
                java.util.UUID.randomUUID(), null, false, null, storedHomeCountry);
    }

    @Test
    void generateToken_storedHomeCellWinsOverAForeignPhone() {
        // A till operator created in this cell with a South African number:
        // the account lives here, so its tokens must say ZW. Derived from the
        // phone they said ZA, and every loyalty call was 409 wrong_cell.
        assertEquals("ZW", jwtUtil.extractHomeCountry(mint("+27832994054", "ZW")));
        assertEquals("ZW", jwtUtil.extractHomeCountry(mint("+15551234567", "zw")));
        assertEquals("ZW", jwtUtil.extractHomeCountry(mint(null, "ZW")));
    }

    @Test
    void generateToken_withNoStoredHomeCell_theDiallingPrefixStillDecides() {
        assertEquals("ZA", jwtUtil.extractHomeCountry(mint("+27832994054", null)));
        assertEquals("KE", jwtUtil.extractHomeCountry(mint("+254712345678", " ")));
        assertNull(jwtUtil.extractHomeCountry(mint("+15551234567", null)));
    }

    @Test
    void generateToken_roundTripsUserUuidAndOrganizerUuid() {
        // The two stable cross-service claims downstream services rely on
        // for caller identity and team scoping. Encoded as strings on the
        // wire (UUID#toString); extract* reads them back as java.util.UUID.
        java.util.UUID userUuid = java.util.UUID.randomUUID();
        java.util.UUID organizerUuid = java.util.UUID.randomUUID();

        String token = jwtUtil.generateToken("organizer@example.com",
                java.util.List.of("EVENT_ORGANIZER"),
                java.util.List.of("ticketing"),
                4, true, "+263771234567",
                null, null, null, null, null, 7L, "Zimbabwe",
                userUuid, organizerUuid);

        assertEquals(userUuid, jwtUtil.extractUserUuid(token));
        assertEquals(organizerUuid, jwtUtil.extractOrganizerUuid(token));
    }

    @Test
    void generateToken_aRetiredTeamMemberRole_carriesNoDisplayName() {
        // TEAM_MEMBER was on the display-name list for the scanner app's
        // "already scanned by" answer. V55 retired it: gate scanners are
        // super-app CUSTOMER sessions, and booking-service records the name
        // their organizer typed. A stray TEAM_MEMBER string is now just
        // another staff role, which carries no name claim.
        String token = jwtUtil.generateToken("tariro@harare-arena.co.zw",
                java.util.List.of("TEAM_MEMBER"), java.util.List.of(),
                0, true, "+263782606983",
                null, null, "Tariro", null, "Chikomo", 1L, "Zimbabwe",
                java.util.UUID.randomUUID(), null);

        org.junit.jupiter.api.Assertions.assertNull(jwtUtil.extractFirstName(token));
        org.junit.jupiter.api.Assertions.assertNull(jwtUtil.extractLastName(token));
    }

    @Test
    void generateToken_emitsDisplayNameClaimsForEventOrganizerToken() {
        // Organizers scan their own gates on small events: their name, not
        // their login email, is what the "already scanned by" answer shows.
        String token = jwtUtil.generateToken("organizer@harare-arena.co.zw",
                java.util.List.of("EVENT_ORGANIZER"), java.util.List.of(),
                4, true, "+263782606983",
                null, null, "Rumbi", null, "Sibanda", 1L, "Zimbabwe",
                java.util.UUID.randomUUID(), null);

        assertEquals("Rumbi", jwtUtil.extractFirstName(token));
        assertEquals("Sibanda", jwtUtil.extractLastName(token));
    }

    @Test
    void generateToken_stillOmitsDisplayNameForOtherStaffRoles() {
        // Defence in depth: the emit-set is an allow-list. Adding a new staff
        // role should NOT silently leak names — re-pin the omission for the
        // staff roles that intentionally stay nameless (MERCHANT_ADMIN /
        // SHOP_ADMIN / SHOP_USER / SUPER_ADMIN don't surface a display name
        // in any FE today and we keep their tokens slim).
        for (String role : java.util.List.of(
                "MERCHANT_ADMIN", "SHOP_ADMIN", "SHOP_USER", "SUPER_ADMIN")) {
            String token = jwtUtil.generateToken("staff@x.co",
                    java.util.List.of(role), java.util.List.of(),
                    0, true, null,
                    null, null, "ShouldBe", null, "Omitted", 1L, null,
                    java.util.UUID.randomUUID(), null);

            assertNull(jwtUtil.extractFirstName(token),
                    "firstName must NOT be emitted on " + role + " tokens");
            assertNull(jwtUtil.extractLastName(token),
                    "lastName must NOT be emitted on " + role + " tokens");
        }
    }

    @Test
    void extractUserUuid_returnsNullForTokensMintedByLegacyOverloads() {
        // Pre-V20 callers (tests, third-party scripts) using the shorter
        // generateToken overloads don't pass UUIDs. The extractor returns
        // null rather than throwing so downstream code that's been
        // migrated can branch on it cleanly.
        String legacy = jwtUtil.generateToken("u@example.com", "CUSTOMER", 2, true);
        assertNull(jwtUtil.extractUserUuid(legacy));
        assertNull(jwtUtil.extractOrganizerUuid(legacy));
    }

    @Test
    void generateToken_emitsMustChangePasswordClaimWhenFlagged() {
        // The defence-in-depth gate. Every service's JwtFilter reads this
        // claim and rejects every non-auth request with 403 password_change_
        // required until the user rotates the temp password. A regression
        // that drops the claim from the wire would re-leak the temp-password
        // session as a full-access JWT — the exact security gap this gate
        // closes.
        String token = jwtUtil.generateToken("temp-pwd-user@example.com",
                java.util.List.of("EVENT_ORGANIZER"), java.util.List.of("ticketing"),
                4, true, "+263771234567",
                null, null, null, null, null, 1L, "Zimbabwe",
                java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
                true);

        assertTrue(jwtUtil.extractMustChangePassword(token));
    }

    @Test
    void generateToken_omitsMustChangePasswordClaimWhenNotFlagged() {
        // Steady-state: a normal login does NOT carry the claim. The
        // extractor returns false on absent claims so legacy / steady-state
        // tokens are unaffected.
        String token = jwtUtil.generateToken("happy-user@example.com",
                java.util.List.of("EVENT_ORGANIZER"), java.util.List.of("ticketing"),
                4, true, "+263771234567",
                null, null, null, null, null, 1L, "Zimbabwe",
                java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
                false);

        assertFalse(jwtUtil.extractMustChangePassword(token));
    }
}
