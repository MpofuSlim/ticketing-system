package innbucks.paymentservice.service;

import innbucks.paymentservice.entity.PaymentRail;

import java.util.EnumSet;
import java.util.Set;

/**
 * The optional "pay from this number" on {@code POST /payments} (TIC-151): on
 * a wallet rail the prompt goes to this number instead of the order's phone.
 * The order's phone still receives the tickets; only the wallet changes.
 */
public final class PayerPhones {

    /** The rails that prompt a phone, so the only ones a payer number means anything on. */
    public static final Set<PaymentRail> WALLET_RAILS =
            EnumSet.of(PaymentRail.ECOCASH, PaymentRail.ONEMONEY, PaymentRail.OMARI);

    /** Said when the number cannot be a Zimbabwean mobile. */
    public static final String INVALID_MESSAGE =
            "Enter the number to pay from as a Zimbabwean mobile number, like 0771234567.";

    private PayerPhones() {
    }

    /**
     * Said when no payer number was sent and the order's own phone cannot be a
     * Zimbabwean mobile (marketplace and voucher orders keep the phone as it
     * was typed). The app answers it by asking for {@code payerPhone}.
     */
    public static String orderPhoneInvalidMessage(String noun) {
        return "The phone number on this " + noun + " is not a Zimbabwean mobile number. " + INVALID_MESSAGE;
    }

    /**
     * A Zimbabwean mobile number in any spelling ({@code 0771234567},
     * {@code 263771234567}, {@code +263 77 123 4567}, {@code 771234567}) as
     * {@code +263771234567}; null when it is not one. Every wallet number we
     * prompt is {@code 07} and eight more digits locally.
     */
    public static String canonical(String typed) {
        if (typed == null) {
            return null;
        }
        String trimmed = typed.strip();
        if (trimmed.isEmpty() || !trimmed.matches("[+0-9 ()\\-]+")) {
            return null;
        }
        String digits = trimmed.replaceAll("\\D", "");
        String subscriber;
        if (digits.length() == 12 && digits.startsWith("263")) {
            subscriber = digits.substring(3);
        } else if (digits.length() == 10 && digits.startsWith("0")) {
            subscriber = digits.substring(1);
        } else if (digits.length() == 9) {
            subscriber = digits;
        } else {
            return null;
        }
        return subscriber.matches("7\\d{8}") ? "+263" + subscriber : null;
    }

    /**
     * Whether two stored or typed numbers are the same phone, by their last
     * nine digits (the ledger keeps the order's phone as it was given). Either
     * missing: false.
     */
    public static boolean sameNumber(String a, String b) {
        String x = lastNine(a);
        String y = lastNine(b);
        return x != null && x.equals(y);
    }

    private static String lastNine(String msisdn) {
        if (msisdn == null) {
            return null;
        }
        String digits = msisdn.replaceAll("\\D", "");
        return digits.length() < 9 ? null : digits.substring(digits.length() - 9);
    }
}
