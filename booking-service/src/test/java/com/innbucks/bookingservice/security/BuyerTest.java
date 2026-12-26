package com.innbucks.bookingservice.security;

import com.innbucks.bookingservice.entity.Booking;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Whose booking is it: the phone the session proved decides, and nothing else does. */
class BuyerTest {

    private static final String PHONE = "+263782606983";

    @Test
    void aProvenPhone_isTheBuyer_inTheFormBookingsAreStoredIn() {
        Buyer buyer = Buyer.of(session("alice@example.com", "0782606983", true), "ZW");

        assertThat(buyer.phoneE164()).isEqualTo(PHONE);
        assertThat(buyer.signInNames()).containsExactlyInAnyOrder(PHONE, "0782606983", "alice@example.com");
        assertThat(buyer.owns(booking("someone@example.com", PHONE))).isTrue();
        assertThat(buyer.owns(booking(null, PHONE))).isTrue();
    }

    @Test
    void anAppCustomerWithNoEmail_isNamedByTheirPhone() {
        Buyer buyer = Buyer.of(session(PHONE, PHONE, true), "ZW");

        assertThat(buyer.signInNames()).isEqualTo(Set.of(PHONE));
    }

    @Test
    void theSameEmailOnAnotherPhone_isNotTheirBooking() {
        Buyer buyer = Buyer.of(session("alice@example.com", PHONE, true), "ZW");

        assertThat(buyer.owns(booking("alice@example.com", "+263770000000"))).isFalse();
        // Nor is a number typed where an email goes.
        assertThat(buyer.owns(booking(PHONE, "+263770000000"))).isFalse();
    }

    @Test
    void aSessionNoPhoneProved_ownsNothing() {
        // A Foundry password sign-in carries the number its account registered
        // with; nothing proved it (TIC-174).
        assertThat(Buyer.of(session("alice@example.com", PHONE, false), "ZW")).isEqualTo(Buyer.NOBODY);
        assertThat(Buyer.of(session("alice@example.com", null, true), "ZW")).isEqualTo(Buyer.NOBODY);
        assertThat(Buyer.of(session("alice@example.com", "not a phone", true), "ZW")).isEqualTo(Buyer.NOBODY);
        assertThat(Buyer.of(new TestingAuthenticationToken("alice@example.com", null), "ZW")).isEqualTo(Buyer.NOBODY);
        assertThat(Buyer.of(null, "ZW")).isEqualTo(Buyer.NOBODY);

        assertThat(Buyer.NOBODY.owns(booking("alice@example.com", PHONE))).isFalse();
    }

    @Test
    void aBookingWithNoPhone_isNobodys() {
        // No phone on either side is not a match.
        assertThat(Buyer.NOBODY.owns(booking("alice@example.com", null))).isFalse();
        assertThat(Buyer.of(session("alice@example.com", PHONE, true), "ZW")
                .owns(booking("alice@example.com", null))).isFalse();
    }

    private static Authentication session(String subject, String phone, boolean phoneProof) {
        var token = new UsernamePasswordAuthenticationToken(subject, null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        token.setDetails(new JwtAuthDetails(subject, phone, null, null, null, null, phoneProof));
        return token;
    }

    private static Booking booking(String email, String phone) {
        return Booking.builder().userEmail(email).phoneNumber(phone).build();
    }
}
