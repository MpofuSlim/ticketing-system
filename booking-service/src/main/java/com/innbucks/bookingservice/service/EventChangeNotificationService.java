package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.client.SmsNotificationClient;
import com.innbucks.bookingservice.client.WhatsAppNotificationClient;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.repository.BookingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Fans a "your event changed / was cancelled" notification out to every
 * CONFIRMED attendee of an event. Triggered by event-service via the internal
 * endpoint on {@link com.innbucks.bookingservice.controller.BookingController}.
 *
 * <p>Channel order: <b>SMS primary → WhatsApp fallback</b>, per recipient. SMS
 * is the universal reach for a one-way alert like this; WhatsApp catches anyone
 * the SMS gateway couldn't deliver to.
 *
 * <p>Runs {@link Async} so the internal HTTP call returns 202 immediately — a
 * popular event could have hundreds of attendees and we must not hold the
 * caller (or event-service's request) open for the whole fan-out. Best-effort
 * per recipient: one customer's gateway failure is logged and the loop
 * continues, so a single bad number never blocks the rest of the broadcast.
 *
 * <p><b>No {@code @Transactional}, on purpose.</b> It used to carry a
 * read-only transaction around the whole method, which held a pooled
 * connection for the entire fan-out — hundreds of sequential SMS/WhatsApp
 * round trips. The attendee read is a single repository call (Spring Data's
 * own read-only transaction, released when it returns), and only plain
 * columns of the returned bookings are read afterwards, so nothing needs a
 * session while sending.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EventChangeNotificationService {

    private final BookingRepository bookingRepository;
    private final SmsNotificationClient smsNotificationClient;
    private final WhatsAppNotificationClient whatsAppNotificationClient;

    /** The pre-TIC-58 shape: an update or a cancellation. Async itself, so no caller ever waits on the fan-out. */
    @Async
    public void broadcast(UUID eventId, String changeType, String eventTitle,
                          String newStartDateTime, String newVenue) {
        broadcast(eventId, changeType, eventTitle, newStartDateTime, newVenue, null, null);
    }

    /**
     * {@code POSTPONED} (TIC-58) adds the refund deadline and the organizer's
     * reason, both already in words; {@code refundUntil} null = no refund
     * offered. A cancellation made through {@code POST /events/{id}/cancel}
     * never comes here: each booking's own notice carries its refund.
     */
    @Async
    public void broadcast(UUID eventId, String changeType, String eventTitle,
                          String newStartDateTime, String newVenue, String refundUntil, String reason) {
        List<Booking> attendees =
                bookingRepository.findByEventIdAndStatus(eventId, Booking.BookingStatus.CONFIRMED);
        if (attendees.isEmpty()) {
            log.info("Event-change broadcast: no confirmed bookings for eventId={} changeType={} — nothing to send",
                    eventId, changeType);
            return;
        }

        boolean cancelled = BookingNotificationCopy.isCancelled(changeType);
        boolean postponed = BookingNotificationCopy.isPostponed(changeType);
        int sent = 0, skipped = 0, failed = 0;
        for (Booking b : attendees) {
            String phone = b.getPhoneNumber();
            if (phone == null || phone.isBlank()) {
                skipped++;
                continue;
            }
            String message = cancelled
                    ? BookingNotificationCopy.cancelled(eventTitle, b.getConfirmationNumber())
                    : postponed
                    ? BookingNotificationCopy.postponed(eventTitle, newStartDateTime, refundUntil, reason,
                            b.getConfirmationNumber())
                    : BookingNotificationCopy.updated(eventTitle, newStartDateTime, newVenue,
                            b.getConfirmationNumber());
            if (deliver(phone, message, b)) {
                sent++;
            } else {
                failed++;
            }
        }
        log.info("Event-change broadcast done eventId={} changeType={} confirmed={} sent={} skipped(noPhone)={} failed={}",
                eventId, changeType, attendees.size(), sent, skipped, failed);
    }

    /** SMS first, WhatsApp on SMS failure. Best-effort — returns false only if both fail. */
    private boolean deliver(String phone, String message, Booking b) {
        try {
            smsNotificationClient.sendSms(phone, message, "EVENT-CHANGE-" + b.getId());
            return true;
        } catch (RuntimeException smsEx) {
            log.warn("Event-change SMS failed bookingId={}, trying WhatsApp: {}", b.getId(), smsEx.getMessage());
        }
        try {
            whatsAppNotificationClient.sendCustomNotification(phone, message);
            return true;
        } catch (RuntimeException waEx) {
            log.warn("Event-change notification failed bookingId={} (both channels): {}",
                    b.getId(), waEx.getMessage());
            return false;
        }
    }

    /** Message copy, split out so it's unit-testable without the async/tx machinery. */
    static final class BookingNotificationCopy {
        private BookingNotificationCopy() {}

        static boolean isCancelled(String changeType) {
            return "CANCELLED".equalsIgnoreCase(changeType);
        }

        static boolean isPostponed(String changeType) {
            return "POSTPONED".equalsIgnoreCase(changeType);
        }

        /**
         * The postponement notice (TIC-58). One line, plain ASCII, with no
         * {@code ! : / ? " * ;}: the same text goes by SMS, whose gateway
         * refuses them, so a time like 19:00 is written 19.00.
         */
        static String postponed(String eventTitle, String newStart, String refundUntil, String reason,
                                String confirmationNumber) {
            StringBuilder sb = new StringBuilder("InnBucks. ").append(oneLine(eventTitle))
                    .append(" has been postponed");
            if (newStart != null && !newStart.isBlank()) {
                sb.append(" to ").append(clock(newStart));
            }
            sb.append(". Your tickets stay valid for the new date.");
            if (reason != null && !reason.isBlank()) {
                String why = oneLine(reason);
                sb.append(' ').append(why.endsWith(".") ? why : why + ".");
            }
            if (refundUntil != null && !refundUntil.isBlank()) {
                sb.append(" If you can't make it, you can get your money back until ").append(clock(refundUntil))
                        .append(". Open your booking in the InnBucks app, or the ticket link we sent you, and "
                                + "choose Refund.");
            }
            sb.append(" Booking ").append(safe(confirmationNumber)).append('.');
            return sb.toString();
        }

        /** 19:00 becomes 19.00: the SMS gateway refuses a colon. */
        static String clock(String text) {
            return text == null ? "" : text.replaceAll("(\\d):(\\d)", "$1.$2");
        }

        private static String oneLine(String text) {
            return text == null ? "" : text.replaceAll("[\\r\\n\\t]+", " ").replaceAll("[!:/?\"*;]", " ")
                    .replaceAll(" {2,}", " ").trim();
        }

        static String cancelled(String eventTitle, String confirmationNumber) {
            return "InnBucks: we're sorry — the event \"" + safe(eventTitle)
                    + "\" has been CANCELLED. Your booking " + safe(confirmationNumber)
                    + " is affected; if you paid, a refund will be processed and our team will be in touch.";
        }

        static String updated(String eventTitle, String newStartDateTime, String newVenue,
                              String confirmationNumber) {
            StringBuilder sb = new StringBuilder("InnBucks: the event \"")
                    .append(safe(eventTitle)).append("\" has been updated.");
            if (newStartDateTime != null && !newStartDateTime.isBlank()) {
                sb.append(" New date and time ").append(clock(newStartDateTime)).append('.');
            }
            if (newVenue != null && !newVenue.isBlank()) {
                sb.append(" New venue: ").append(newVenue).append('.');
            }
            sb.append(" Booking ref: ").append(safe(confirmationNumber))
                    .append(". See the InnBucks app for details.");
            return sb.toString();
        }

        private static String safe(String s) {
            return s == null ? "" : s;
        }
    }
}
