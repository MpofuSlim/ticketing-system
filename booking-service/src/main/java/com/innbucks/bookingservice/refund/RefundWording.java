package com.innbucks.bookingservice.refund;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * How we tell a buyer what they get back. One wording for the message sent
 * after a cancellation or a refund and for the buyer's ticket pages (TIC-128),
 * so the page and the SMS never disagree. Plain ASCII with none of
 * {@code ! : / ? " * ;}: the same text goes by SMS. The amount carries the
 * currency's buyer label ("USD 25.00", "ZiG 670.00", TIC-181), never "$",
 * which the SMS gateway has never been proven to take.
 */
public final class RefundWording {

    private RefundWording() {
    }

    /** The sentences after "is cancelled": what comes back, from whom. Starts with a space. */
    public static String moneyBack(BookingRefund refund) {
        if (refund == null) {
            return " Nothing was charged for it.";
        }
        return moneyBack(refund.getAmount(), refund.getCurrency(),
                refund.getRefundedBy() == BookingRefund.RefundedBy.ORGANIZER,
                refund.getPointsUsed() != null && refund.getPointsUsed().signum() > 0);
    }

    /** The same sentences for a refund not taken yet (the ticket page's offer). Starts with a space. */
    public static String moneyBack(BigDecimal amount, String currency, boolean organizerPays, boolean pointsBack) {
        StringBuilder sb = new StringBuilder();
        boolean money = amount != null && amount.signum() > 0;
        String shown = money ? com.innbucks.bookingservice.util.Money.label(currency) + " " + amount.setScale(2, RoundingMode.HALF_UP).toPlainString() : null;
        if (money && organizerPays) {
            sb.append(" You paid cash at the box office, so please collect your ").append(shown)
                    .append(" from the organiser.");
        } else if (money) {
            sb.append(" You will get ").append(shown)
                    .append(" back. InnBucks will send it to you and let you know when it is on its way.");
        }
        if (pointsBack) {
            sb.append(" The points you paid with will be given back too.");
        }
        if (!money && !pointsBack) {
            sb.append(" Nothing was charged for it.");
        }
        return sb.toString();
    }
}
