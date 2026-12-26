package com.innbucks.bookingservice.service;

import org.springframework.lang.Nullable;

import java.util.Set;
import java.util.UUID;

/**
 * Which events an organizer report covers: every event in scope, one event, or
 * every date of one series (TIC-72). The organizer scope applies on top of it.
 *
 * @param eventId        the one event, or null
 * @param seriesId       the series, or null
 * @param seriesEventIds the series' dates; empty unless {@code seriesId} is set
 */
public record ReportEvents(UUID eventId, UUID seriesId, Set<UUID> seriesEventIds) {

    public ReportEvents {
        seriesEventIds = seriesEventIds == null ? Set.of() : Set.copyOf(seriesEventIds);
    }

    public static ReportEvents all() {
        return new ReportEvents(null, null, Set.of());
    }

    /** One event, or every event when {@code eventId} is null. */
    public static ReportEvents event(UUID eventId) {
        return new ReportEvents(eventId, null, Set.of());
    }

    public static ReportEvents series(UUID seriesId, Set<UUID> dateIds) {
        return new ReportEvents(null, seriesId, dateIds);
    }

    public boolean isSeries() {
        return seriesId != null;
    }

    /** The events to read, null for every event. A series with no dates reads none. */
    @Nullable
    public Set<UUID> eventIds() {
        if (isSeries()) {
            return seriesEventIds;
        }
        return eventId == null ? null : Set.of(eventId);
    }
}
