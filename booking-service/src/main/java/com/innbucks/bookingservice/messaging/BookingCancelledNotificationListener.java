package com.innbucks.bookingservice.messaging;

import com.innbucks.bookingservice.client.EmailNotificationClient;
import com.innbucks.bookingservice.client.SmsNotificationClient;
import com.innbucks.bookingservice.client.WhatsAppNotificationClient;
import com.innbucks.bookingservice.config.AsyncConfig;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.event.BookingDomainEvent;
import com.innbucks.bookingservice.repository.BookingRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Tells the customer when their booking is cancelled. Fires on
 * {@link BookingDomainEvent.BookingCancelled} AFTER the cancelling transaction
 * commits — covers all three cancel paths (customer cancel, hold expiry, and an
 * admin reversal of a CONFIRMED booking).
 *
 * <p><b>Not every cancellation is announced</b> (D16, on {@code reason}, V25):
 * <ul>
 *   <li>{@code BUYER_RELEASED} — the buyer released the booking themselves
 *       (P2-4); telling them it was cancelled tells them nothing.</li>
 *   <li>{@code EXPIRED} with no {@code paymentOpenUntil} — a hold nobody ever
 *       started to pay for simply lapsed. An on-sale abandons thousands of
 *       these, and each notice costs money. One where a payment WAS started
 *       still gets it: that buyer may be wondering where their tickets went.</li>
 *   <li>a booking that is CONFIRMED by the time this runs — a late payment
 *       resurrected it after the cancellation committed; its tickets are on
 *       their way.</li>
 * </ul>
 * Every other cancellation is announced exactly as before.
 *
 * <p>The wording adapts to whether money was involved: a CONFIRMED booking that
 * an admin reversed sets {@code availabilityReleased=true} (set ONLY by
 * {@code reverseConfirmedBooking}), so that's the refund case; everything else
 * is a PENDING hold that was never paid.
 *
 * <p>Two independent best-effort destinations: the email address, and the phone
 * number — where the phone leg is <b>SMS first, WhatsApp only if the SMS send
 * fails</b>, mirroring {@code EventChangeNotificationService.deliver}. SMS
 * reaches a customer who has no WhatsApp, no data, or no smartphone, which is
 * the population most likely to miss a cancellation notice entirely. It is
 * deliberately a fallback chain rather than both channels: a cancellation is one
 * message, and sending it twice is both confusing and billable. A failure on any
 * leg never affects the committed cancellation. No QR here — a cancellation
 * isn't a ticket.
 *
 * <p><b>Async, and deliberately NOT {@code @Transactional}</b> — same reason as
 * {@link BookingConfirmedNotificationListener}. The hold-expiry sweep
 * ({@code BookingExpirationService.expirePending}) cancels hold after hold on
 * the single scheduler thread (one short transaction each), and a synchronous
 * listener would pay every hold's email + SMS round trips there, holding two
 * pooled connections each time (the committed one, plus the listener's
 * {@code REQUIRES_NEW}) — which is what it did when the sweep still cancelled a
 * whole batch in one transaction.
 * The read below is a single repository call; no connection is held while
 * sending.
 */
@Component
@Slf4j
public class BookingCancelledNotificationListener {

    private final BookingRepository bookingRepository;
    private final EmailNotificationClient email;
    private final SmsNotificationClient sms;
    private final WhatsAppNotificationClient whatsApp;

    private com.innbucks.bookingservice.refund.BookingRefundRepository refunds;
    private com.innbucks.bookingservice.refund.EventCancellationRepository eventCancellations;
    private NoticeRecipientBudget recipientBudget;

    /**
     * The per-recipient allowance for notices about unpaid holds (TIC-187);
     * absent in hand-built tests, where every notice is sent.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecipientBudget(NoticeRecipientBudget recipientBudget) {
        this.recipientBudget = recipientBudget;
    }

    /** Refunds owed (V37, TIC-58); absent in hand-built tests, where no event is ever cancelled. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRefunds(com.innbucks.bookingservice.refund.BookingRefundRepository refunds) {
        this.refunds = refunds;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEventCancellations(
            com.innbucks.bookingservice.refund.EventCancellationRepository eventCancellations) {
        this.eventCancellations = eventCancellations;
    }

    public BookingCancelledNotificationListener(BookingRepository bookingRepository,
                                                EmailNotificationClient email,
                                                SmsNotificationClient sms,
                                                WhatsAppNotificationClient whatsApp) {
        this.bookingRepository = bookingRepository;
        this.email = email;
        this.sms = sms;
        this.whatsApp = whatsApp;
    }

    @Async(AsyncConfig.TICKET_DELIVERY_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onBookingCancelled(BookingDomainEvent.BookingCancelled event) {
        if (event.reason() == Booking.CancelReason.BUYER_RELEASED) {
            log.info("BookingCancelled listener: released by the buyer bookingId={} — no notice", event.bookingId());
            return;
        }
        Booking booking = bookingRepository.findById(event.bookingId()).orElse(null);
        if (booking == null) {
            log.warn("BookingCancelled listener: booking not found bookingId={} — skipping notifications",
                    event.bookingId());
            return;
        }
        if (booking.getStatus() == Booking.BookingStatus.CONFIRMED) {
            log.info("BookingCancelled listener: booking was resurrected by a late payment bookingId={} — no notice",
                    booking.getId());
            return;
        }
        if (event.reason() == Booking.CancelReason.EXPIRED && booking.getPaymentOpenUntil() == null) {
            log.debug("BookingCancelled listener: unpaid hold lapsed, no payment was ever started bookingId={} "
                    + "— no notice", booking.getId());
            return;
        }

        // The organizer cancelled or postponed the event (TIC-58): the notice
        // says what the buyer gets back and from whom.
        if (event.reason() == Booking.CancelReason.ORGANIZER_CANCELLED
                || event.reason() == Booking.CancelReason.POSTPONEMENT_REFUND) {
            if (event.reason() == Booking.CancelReason.ORGANIZER_CANCELLED && !booking.isAvailabilityReleased()) {
                // An unpaid hold: nothing was bought, so nothing to tell. A payment
                // that lands later is recorded as a refund owed and announced then.
                log.debug("BookingCancelled listener: unpaid hold of a cancelled event bookingId={} — no notice",
                        booking.getId());
                return;
            }
            com.innbucks.bookingservice.refund.BookingRefund refund = refunds == null ? null
                    : refunds.findByBookingId(booking.getId()).orElse(null);
            com.innbucks.bookingservice.refund.EventCancellation cancellation =
                    event.reason() == Booking.CancelReason.ORGANIZER_CANCELLED && eventCancellations != null
                            ? eventCancellations.findById(booking.getEventId()).orElse(null) : null;
            String title = refund != null && refund.getEventTitle() != null ? refund.getEventTitle()
                    : cancellation != null ? cancellation.getTitle() : null;
            String text = event.reason() == Booking.CancelReason.ORGANIZER_CANCELLED
                    ? eventCancelledText(booking, title, cancellation == null ? null : cancellation.getReason(), refund)
                    : postponementRefundText(booking, title, refund);
            String subj = event.reason() == Booking.CancelReason.ORGANIZER_CANCELLED
                    ? "Event cancelled - your InnBucks booking " + booking.getConfirmationNumber()
                    : "Your refund for InnBucks booking " + booking.getConfirmationNumber();
            String reference = "CANCEL-" + booking.getConfirmationNumber() + "-"
                    + java.util.UUID.randomUUID().toString().substring(0, 6);
            sendEverywhere(booking, subj, text, reference);
            return;
        }

        // A voided box office sale (V35): the cash went back over the counter,
        // so no "refund in progress" line; the buyer is told the tickets are
        // void and to see the box office.
        boolean cashVoid = event.reason() == Booking.CancelReason.CASH_VOIDED;
        boolean refund = !cashVoid && booking.isAvailabilityReleased();
        // Ref <=46 chars (API limit), unique per send; subject plain ASCII —
        // the API rejects typographic punctuation in subjects ("Invalid subject").
        String ref = "CANCEL-" + booking.getConfirmationNumber() + "-"
                + java.util.UUID.randomUUID().toString().substring(0, 6);
        String subject = refund
                ? "Your InnBucks booking " + booking.getConfirmationNumber() + " was cancelled - refund in progress"
                : "Your InnBucks booking " + booking.getConfirmationNumber() + " was cancelled";
        String message = cashVoid ? cashVoidText(booking) : buildCancellationText(booking, refund);

        // A hold nobody paid for (TIC-187): the email and phone were typed by
        // whoever booked, so each recipient gets at most its day's allowance of
        // these. Paid bookings (refund), voided cash sales and the organizer's
        // cancellation above are never capped.
        boolean capped = !cashVoid && !refund && recipientBudget != null;

        String emailAddr = booking.getUserEmail();
        if (emailAddr != null && !emailAddr.isBlank()
                && withinAllowance(capped, NoticeRecipientBudget.Channel.EMAIL, emailAddr, booking)) {
            try {
                email.sendEmail(emailAddr, subject, message, ref);
                // Log the reference we actually SENT, not the confirmation
                // number: the email and SMS legs share one reference precisely
                // so they correlate in the notification API's logs, and printing
                // a different value here defeats that.
                log.info("Booking-cancel email sent bookingId={} ref={} confirmation={} refund={}",
                        booking.getId(), ref, booking.getConfirmationNumber(), refund);
            } catch (RuntimeException ex) {
                log.warn("Booking-cancel email failed bookingId={} (booking still CANCELLED): {}",
                        booking.getId(), ex.getMessage());
            }
        }

        String phone = booking.getPhoneNumber();
        if (phone != null && !phone.isBlank()
                && withinAllowance(capped, NoticeRecipientBudget.Channel.PHONE, phone, booking)) {
            deliverToPhone(phone, message, ref, booking);
        }

        if ((emailAddr == null || emailAddr.isBlank()) && (phone == null || phone.isBlank())) {
            log.warn("BookingCancelled listener: no email or phone on booking {} — no cancel notice sent",
                    booking.getConfirmationNumber());
        }
    }

    private boolean withinAllowance(boolean capped, NoticeRecipientBudget.Channel channel, String recipient,
                                    Booking booking) {
        if (!capped || recipientBudget.trySpend(channel, recipient)) {
            return true;
        }
        log.info("Booking-cancel {} notice not sent bookingId={}: the recipient had its day's allowance",
                channel.name().toLowerCase(java.util.Locale.ROOT), booking.getId());
        return false;
    }

    private void sendEverywhere(Booking booking, String subject, String message, String ref) {
        String emailAddr = booking.getUserEmail();
        if (emailAddr != null && !emailAddr.isBlank()) {
            try {
                email.sendEmail(emailAddr, subject, message, ref);
                log.info("Booking-cancel email sent bookingId={} ref={}", booking.getId(), ref);
            } catch (RuntimeException ex) {
                log.warn("Organizer-cancel or refund email failed bookingId={} ref={}: {}",
                        booking.getId(), ref, ex.getMessage());
            }
        }
        String phone = booking.getPhoneNumber();
        if (phone != null && !phone.isBlank()) {
            deliverToPhone(phone, message, ref, booking);
        }
    }

    /**
     * The organizer cancelled the event (TIC-58). Plain ASCII with no
     * {@code ! : / ? " * ;}: the same text goes by SMS. Amounts are written
     * "USD 25.00", because the gateway refuses "$".
     */
    static String eventCancelledText(Booking booking, String title, String reason,
                                     com.innbucks.bookingservice.refund.BookingRefund refund) {
        StringBuilder sb = new StringBuilder("InnBucks. ")
                .append(title == null || title.isBlank() ? "Your event" : oneLine(title, 120))
                .append(" has been cancelled by the organiser.");
        if (reason != null && !reason.isBlank()) {
            String why = oneLine(reason, 200);
            sb.append(" They said ").append(why).append(why.endsWith(".") ? "" : ".");
        }
        sb.append(" Your booking ").append(booking.getConfirmationNumber())
                .append(" is cancelled and its tickets no longer get you in.");
        sb.append(moneyBack(refund));
        return sb.toString();
    }

    /** The buyer took the refund their organizer offered after a postponement (TIC-58). */
    static String postponementRefundText(Booking booking, String title,
                                         com.innbucks.bookingservice.refund.BookingRefund refund) {
        StringBuilder sb = new StringBuilder("InnBucks. Your booking ").append(booking.getConfirmationNumber());
        if (title != null && !title.isBlank()) {
            sb.append(" for ").append(oneLine(title, 120));
        }
        sb.append(" is cancelled, as you asked, and its tickets no longer get you in.");
        sb.append(moneyBack(refund));
        return sb.toString();
    }

    private static String moneyBack(com.innbucks.bookingservice.refund.BookingRefund refund) {
        return com.innbucks.bookingservice.refund.RefundWording.moneyBack(refund);
    }

    private static String oneLine(String text, int max) {
        String flat = text.replaceAll("[\\r\\n\\t]+", " ").replaceAll("[!:/?\"*;]", " ")
                .replaceAll(" {2,}", " ").trim();
        return flat.length() <= max ? flat : flat.substring(0, max - 3).trim() + "...";
    }

    /**
     * SMS first, WhatsApp only if the SMS send fails. Same shape as
     * {@code EventChangeNotificationService.deliver}, and best-effort throughout:
     * the booking is already CANCELLED and committed, so no delivery outcome may
     * propagate out of here.
     *
     * <p>The SMS reference is the same {@code CANCEL-<conf>-<rand>} value the
     * email carries, so both legs of one cancellation correlate in the
     * notification API's logs.
     */
    private void deliverToPhone(String phone, String message, String ref, Booking booking) {
        try {
            sms.sendSms(phone, message, ref);
            log.info("Booking-cancel SMS sent bookingId={} ref={}", booking.getId(), ref);
            return;
        } catch (RuntimeException smsEx) {
            log.warn("Booking-cancel SMS failed bookingId={}, trying WhatsApp: {}",
                    booking.getId(), smsEx.getMessage());
        }
        try {
            whatsApp.sendCustomNotification(phone, message);
            log.info("Booking-cancel WhatsApp sent bookingId={} ref={}", booking.getId(), ref);
        } catch (RuntimeException waEx) {
            log.warn("Booking-cancel notification failed bookingId={} (both phone channels; "
                    + "booking still CANCELLED): {}", booking.getId(), waEx.getMessage());
        }
    }

    /**
     * Copy shared by every channel. Written to survive {@code SmsTextSanitizer}
     * UNCHANGED — the notification API rejects {@code ! : / ? " * ;} outright and
     * the sanitizer rewrites them, so a question mark here would reach the
     * customer as a full stop. Hence "Contact InnBucks support if you have any
     * questions." rather than "Questions?", and a comma rather than the em dash
     * the refund line used to carry.
     */
    /** Plain ASCII with no colon or semicolon: the same text goes by SMS, whose gateway refuses them. */
    static String cashVoidText(Booking booking) {
        return "Your booking " + booking.getConfirmationNumber() + " was cancelled at the box office where you "
                + "bought it, and its tickets no longer get you in. Please speak to the box office about your money.";
    }

    private String buildCancellationText(Booking booking, boolean refund) {
        String ref = booking.getConfirmationNumber();
        if (refund) {
            return "Your booking " + ref + " has been cancelled. If a payment was taken, your refund is being "
                    + "processed, please allow a few business days. Contact InnBucks support if you have "
                    + "any questions.";
        }
        return "Your booking " + ref + " has been cancelled and your reserved seats released. "
                + "You can book again anytime.";
    }
}
