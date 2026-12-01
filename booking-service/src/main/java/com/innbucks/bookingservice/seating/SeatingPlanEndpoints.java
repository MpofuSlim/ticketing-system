package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventLookupDTO;
import com.innbucks.bookingservice.dto.SeriesDateIdsDTO;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.exception.DependencyUnavailableException;
import com.innbucks.bookingservice.exception.NotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The seating plan endpoints' work (TIC-36): every remote read happens here,
 * with no transaction open (the event and its owner from event-service, the
 * approved map, the ticket types from seat-service), and only then the
 * {@link SeatingPlanService} transaction.
 *
 * <p>Who: the event's organizer; InnBucks staff (SUPER_ADMIN and
 * PRODUCT_MANAGER change, PRODUCT_OFFICER reads). Another organizer's event is
 * the same 404 as an unknown one. Both owner reads FAIL CLOSED: no answer from
 * event-service is a 503, never a pass.
 */
@Component
@Slf4j
public class SeatingPlanEndpoints {

    static final String NOT_A_TEMPLATE = "NOT_A_SERIES_TEMPLATE";
    static final int BATCH = 100;

    private final SeatingPlanService service;
    private final SeatingMapReader maps;
    private final EventServiceClient events;
    private final SeatServiceClient seats;
    private final String internalToken;

    public SeatingPlanEndpoints(SeatingPlanService service, SeatingMapReader maps, EventServiceClient events,
                                SeatServiceClient seats,
                                @Value("${innbucks.internal-api-token:}") String internalToken) {
        this.service = service;
        this.maps = maps;
        this.events = events;
        this.seats = seats;
        this.internalToken = internalToken;
    }

    /** The caller, as far as a seating plan cares. */
    public record Caller(UUID organizerUuid, boolean staff, String actor) { }

    public SeatingPlanDtos.PlanView get(UUID eventId, Caller caller) {
        requireEvent(eventId, caller);
        return service.find(eventId)
                .map(view -> SeatingPlanDtos.PlanView.of(view, caller.staff()))
                .orElseThrow(() -> new NotFoundException("Seating plan not found"));
    }

    public SeatingPlanDtos.CheckView check(UUID eventId, SeatingPlanDtos.PlanBody body, Caller caller) {
        EventLookupDTO event = requireEvent(eventId, caller);
        PlanRequest request = body.toRequest();
        SeatingMap map = maps.approved(request.layoutVersionId());
        CheckedPlan checked = SeatingPlanValidator.check(request, map, categoryIds(eventId),
                event.getTotalCapacity());
        return new SeatingPlanDtos.CheckView(checked.totalPlaces(), event.getTotalCapacity(),
                checked.placesByCategory());
    }

    public SeatingPlanDtos.PlanView save(UUID eventId, SeatingPlanDtos.PlanBody body, Caller caller) {
        EventLookupDTO event = requireEvent(eventId, caller);
        PlanRequest request = body.toRequest();
        SeatingMap map = maps.approved(request.layoutVersionId());
        Set<UUID> categories = categoryIds(eventId);
        SeatingPlanService.PlanView saved = service.save(eventId, body.revision(), request, map, categories,
                event.getTotalCapacity(), true, caller.actor());
        return SeatingPlanDtos.PlanView.of(saved, caller.staff());
    }

    /**
     * Puts a series template's plan on its dates again, each date in its own
     * transaction: a date with its own changes, or with places taken, keeps
     * its plan.
     */
    public SeatingPlanDtos.ApplyView applyToDates(UUID templateEventId, Caller caller) {
        EventLookupDTO template = requireEvent(templateEventId, caller);
        if (!"TEMPLATE".equals(template.getSeriesState()) || template.getSeriesId() == null) {
            throw new ApiProblemException(HttpStatus.CONFLICT, NOT_A_TEMPLATE,
                    "This event isn't a series template. Save a plan on it directly.");
        }
        if (service.find(templateEventId).isEmpty()) {
            throw new NotFoundException("Seating plan not found");
        }
        SeriesDateIdsDTO series = answer(() -> events.seriesDates(template.getSeriesId(), internalToken),
                "We couldn't read this series' dates just now. Try again.");
        List<UUID> dates = series.getEventIds() == null ? List.of() : series.getEventIds().stream()
                .filter(id -> !id.equals(templateEventId)).toList();
        Map<UUID, String> templateTypes = names(answer(() -> seats.categoriesForEvent(templateEventId), TYPES));
        Map<UUID, Map<UUID, String>> dateTypes = new HashMap<>();
        for (int from = 0; from < dates.size(); from += BATCH) {
            List<UUID> batch = dates.subList(from, Math.min(dates.size(), from + BATCH));
            for (CategoryLookupDTO c : answer(() -> seats.categoriesForEvents(batch), TYPES)) {
                if (c.getEventId() != null && c.getSeatCategoryId() != null) {
                    dateTypes.computeIfAbsent(c.getEventId(), id -> new LinkedHashMap<>())
                            .put(c.getSeatCategoryId(), c.getName());
                }
            }
        }
        List<SeatingPlanDtos.DateOutcome> outcomes = new ArrayList<>();
        for (UUID date : dates) {
            Map<UUID, UUID> mapping = CategoryNameMapping.byName(templateTypes,
                    dateTypes.getOrDefault(date, Map.of()));
            outcomes.add(new SeatingPlanDtos.DateOutcome(date,
                    service.applyTemplate(templateEventId, date, mapping, caller.actor())));
        }
        log.info("Seating plan applied to series dates templateEventId={} dates={}", templateEventId,
                outcomes.size());
        return new SeatingPlanDtos.ApplyView(templateEventId, outcomes);
    }

    private EventLookupDTO requireEvent(UUID eventId, Caller caller) {
        EventLookupDTO event;
        try {
            ApiResult<EventLookupDTO> found = events.getEventInternal(eventId, internalToken);
            event = found == null ? null : found.getData();
        } catch (RuntimeException e) {
            log.warn("Seating plan event read failed eventId={} cause={}", eventId, e.getClass().getSimpleName());
            event = null;
        }
        if (event == null) {
            throw new DependencyUnavailableException("We couldn't check this event just now. Try again.");
        }
        if (!caller.staff() && (caller.organizerUuid() == null
                || !caller.organizerUuid().equals(event.getTenantUserUuid()))) {
            throw new NotFoundException("Event not found");
        }
        return event;
    }

    private Set<UUID> categoryIds(UUID eventId) {
        return new LinkedHashSet<>(names(answer(() -> seats.categoriesForEvent(eventId), TYPES)).keySet());
    }

    private static Map<UUID, String> names(List<CategoryLookupDTO> categories) {
        Map<UUID, String> byId = new LinkedHashMap<>();
        for (CategoryLookupDTO c : categories) {
            if (c.getSeatCategoryId() != null) {
                byId.put(c.getSeatCategoryId(), c.getName());
            }
        }
        return byId;
    }

    private static final String TYPES = "We couldn't read this event's ticket types just now. Try again.";

    /** The answer's data; a failed or empty answer is a 503 (could not ask), never "nothing". */
    private static <T> T answer(java.util.function.Supplier<ApiResult<T>> call, String unavailable) {
        ApiResult<T> result;
        try {
            result = call.get();
        } catch (RuntimeException e) {
            log.warn("Seating plan read failed cause={}", e.getClass().getSimpleName());
            result = null;
        }
        if (result == null || result.getData() == null) {
            throw new DependencyUnavailableException(unavailable);
        }
        return result.getData();
    }
}
