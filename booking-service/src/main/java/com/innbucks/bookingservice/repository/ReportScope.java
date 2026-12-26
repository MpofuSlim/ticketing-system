package com.innbucks.bookingservice.repository;

import org.springframework.lang.Nullable;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.UUID;

/**
 * Which bookings a report reads: whose events, which of them, and when.
 *
 * @param organizerUuid whose events; null = every organizer's (platform staff:
 *                      the controllers never pass null for an organizer)
 * @param eventIds      these events only; null = every event, empty = none
 * @param start         from this moment (UTC), included; null = from the first
 * @param end           up to this moment (UTC), excluded; null = to the last
 */
public record ReportScope(@Nullable UUID organizerUuid, @Nullable Collection<UUID> eventIds,
                          @Nullable LocalDateTime start, @Nullable LocalDateTime end) {
}
