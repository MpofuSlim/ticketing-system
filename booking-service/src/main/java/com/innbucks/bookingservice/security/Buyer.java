package com.innbucks.bookingservice.security;

import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.util.MsisdnValidator;
import org.springframework.security.core.Authentication;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * A signed-in caller as the buyer of a booking: the phone number their session
 * proved (TIC-174), in the E.164 form bookings are stored in. {@link #owns} is
 * the one rule for "is this booking the caller's own?".
 *
 * <p><b>Never the sign-in name.</b> It is the account's email when there is one,
 * and an account can hold an email nobody checked, while the email on a booking
 * is whatever the buyer or the seller typed. Two typed values that match prove
 * nothing. The phone does: a booking made with a session always carries that
 * session's phone, and a typed phone is where the tickets are sent.
 *
 * <p>A session no phone proved (a Foundry password sign-in) owns no booking.
 *
 * @param phoneE164   the proven phone, or null
 * @param signInNames what a booking made in the app on that phone holds as its
 *                    email: the sign-in name, which is the phone itself while
 *                    the account has no email
 */
public record Buyer(String phoneE164, Set<String> signInNames) {

    /** A caller who owns no booking. */
    public static final Buyer NOBODY = new Buyer(null, Set.of());

    public static Buyer of(Authentication authentication, String deploymentCountry) {
        String proven = AuthenticatedCaller.provenPhone(authentication);
        String phone = MsisdnValidator.normalizeToE164(proven, deploymentCountry).orElse(null);
        if (proven == null || phone == null) {
            return NOBODY;
        }
        Set<String> names = new LinkedHashSet<>();
        names.add(phone);
        names.add(proven.trim());
        String signInName = authentication.getName();
        if (signInName != null && !signInName.isBlank()) {
            names.add(signInName);
        }
        return new Buyer(phone, Set.copyOf(names));
    }

    /** True when the booking was made on the phone this caller proved. */
    public boolean owns(Booking booking) {
        return phoneE164 != null && phoneE164.equals(booking.getPhoneNumber());
    }
}
