package com.innbucks.eventservice.scheduler;

import com.innbucks.eventservice.repository.EventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Removes stored banners (V37) that no event shows any more: replaced or
 * cleared ones, and those only deleted events still named. Here and not after
 * each change, so every way an event stops showing a banner is covered and
 * none of them waits for it.
 *
 * <p>No lock: each run is one short transaction that takes only what nobody
 * names or holds, so replicas running at once share the work
 * ({@link EventRepository#deleteUnusedBanners}). A run that fails, for one
 * because a banner came back into use as it was being removed, changes
 * nothing and the next one tries again.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class UnusedBannerCleanup {

    /** Per run; the rest goes at the next one. Up to 10 MB each. */
    static final int PER_RUN = 100;

    private final EventRepository events;

    @Scheduled(cron = "${events.banners.cleanup-cron:30 */10 * * * *}", zone = "UTC")
    public void run() {
        try {
            int removed = events.deleteUnusedBanners(PER_RUN);
            if (removed > 0) {
                log.info("Unused banners removed count={}", removed);
            }
        } catch (RuntimeException e) {
            log.warn("Unused banners not removed this time error={}", e.toString());
        }
    }
}
