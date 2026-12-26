package com.innbucks.bookingservice.queue;

import com.innbucks.bookingservice.service.BookingService;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Moves every live queue forward at its event's rate (TIC-52), and takes out
 * the places whose turn is over. One replica at a time (ShedLock); each step is
 * one Redis script, so a run that stops halfway leaves every line consistent.
 * The event's sales window is read live: a queue moves only while its event is
 * ON_SALE, holds while it is not yet on sale or paused, and is cleared a while
 * after the event has no queue or is over. event-service not answering: the
 * line holds.
 */
@Component
@Slf4j
public class QueueAdmissionJob {

    private final QueueService queue;
    private final QueueStore store;
    private final BookingService bookings;

    public QueueAdmissionJob(QueueService queue, QueueStore store, BookingService bookings) {
        this.queue = queue;
        this.store = store;
        this.bookings = bookings;
    }

    // initialDelay 0 by default, as before; the it profile moves the first tick
    // out of the test run (TIC-170).
    @Scheduled(fixedDelayString = "${app.booking.queue.tick-ms:5000}",
            initialDelayString = "${app.booking.queue.initial-delay-ms:0}")
    @SchedulerLock(name = "QueueAdmissionJob.advance", lockAtMostFor = "PT1M", lockAtLeastFor = "PT2S")
    public void advance() {
        java.util.Set<UUID> events;
        try {
            events = store.queuedEvents();
        } catch (RuntimeException ex) {
            log.warn("Queue admission skipped, Redis not answering reason={}", ex.getClass().getSimpleName());
            return;
        }
        for (UUID eventId : events) {
            try {
                queue.advance(eventId, bookings.liveSalesWindow(eventId));
            } catch (RuntimeException ex) {
                log.warn("Queue admission failed for one event eventId={} reason={}", eventId,
                        ex.getClass().getSimpleName());
            }
        }
    }
}
