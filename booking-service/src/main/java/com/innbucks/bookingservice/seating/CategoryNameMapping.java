package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.exception.ApiProblemException;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Maps a series template's ticket types to one date's (TIC-6). A date copies
 * its ticket types from the template by NAME (seat-service's layout copy), so
 * "VIP" on the template is "VIP" on the date with a new id. Names match in any
 * letter case, ignoring spaces at either end.
 */
public final class CategoryNameMapping {

    private CategoryNameMapping() {
    }

    /**
     * Template category id to the date's category id, for every template
     * ticket type the date has. Two of the date's ticket types with one name
     * can't be told apart, so that name maps to nothing (409
     * {@value SeatingPlanService#TICKET_TYPES_DIFFER} when a block needs it).
     *
     * @param template the template's ticket types, id to name
     * @param date     the date's ticket types, id to name
     */
    public static Map<UUID, UUID> byName(Map<UUID, String> template, Map<UUID, String> date) {
        Map<String, UUID> dateByName = new HashMap<>();
        List<String> ambiguous = new ArrayList<>();
        date.forEach((id, name) -> {
            String key = key(name);
            if (key != null && dateByName.putIfAbsent(key, id) != null) {
                ambiguous.add(key);
            }
        });
        ambiguous.forEach(dateByName::remove);
        Map<UUID, UUID> mapped = new LinkedHashMap<>();
        template.forEach((id, name) -> {
            String key = key(name);
            UUID target = key == null ? null : dateByName.get(key);
            if (target != null) {
                mapped.put(id, target);
            }
        });
        return mapped;
    }

    /** The template ticket types {@link #byName} could not map, by name; for a refusal's message. */
    public static List<String> unmappedNames(Map<UUID, String> template, Map<UUID, UUID> mapped) {
        List<String> names = new ArrayList<>();
        template.forEach((id, name) -> {
            if (!mapped.containsKey(id)) {
                names.add(name);
            }
        });
        return names;
    }

    /** A refusal naming the ticket types the date lacks. */
    public static ApiProblemException missing(List<String> names) {
        return new ApiProblemException(HttpStatus.CONFLICT, SeatingPlanService.TICKET_TYPES_DIFFER,
                "This date doesn't have every ticket type the series' seating plan sells.",
                Map.of("missingTicketTypes", List.copyOf(names)));
    }

    private static String key(String name) {
        return name == null || name.isBlank() ? null : name.trim().toLowerCase(Locale.ROOT);
    }
}
