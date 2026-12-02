package com.innbucks.bookingservice.seating;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.innbucks.bookingservice.client.EventServiceClient;
import com.innbucks.bookingservice.client.SeatServiceClient;
import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.dto.CategoryLookupDTO;
import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.exception.DependencyUnavailableException;
import com.innbucks.bookingservice.exception.NotFoundException;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The seating plan as buyers see it (TIC-41): two public, unauthenticated
 * reads.
 *
 * <ul>
 *   <li>{@link #plan}: which ticket type sells where, and the approved map's
 *       version (the map itself is event-service's public, immutable
 *       {@code GET /seating-layouts/approved/{versionId}}).</li>
 *   <li>{@link #availability}: per block a level, the ticket type's current
 *       price, and for blocks sold by seat the places taken (held, sold, or kept
 *       off sale); every other seat of the block is free. Cached for a few
 *       seconds at the edge.</li>
 * </ul>
 *
 * <p><b>Only what a buyer may already see.</b> A plan that is not PUBLISHED, an
 * event that is not published (a draft, rejected, deleted or unknown) and
 * seat sales switched off are all the same 404, so a draft's existence never
 * leaks. When event-service can't say whether the event is published, the
 * answer is 503, never the plan. A count block (standing, unreserved) gets a
 * level and no count: exact counts stay with the organizer
 * ({@code GET /seating-plans/events/{id}}).
 *
 * <p>No transaction: the remote questions (event-service, seat-service) are
 * asked first, then the plan and its stock are read, each read short.
 */
@Service
@Slf4j
public class SeatingPublicView {

    /** How often a client should poll availability, in seconds. */
    public static final int POLL_SECONDS = 10;

    /** How long the edge may cache an availability answer, in seconds. */
    public static final int CACHE_SECONDS = 5;

    /** At or below this many places left (or a tenth of the block) a block is FEW_LEFT. */
    static final int FEW_LEFT = 10;

    public enum Level { AVAILABLE, FEW_LEFT, SOLD_OUT, NOT_ON_SALE }

    private final SeatingPlanRepository plans;
    private final SeatingPlanBlockRepository blocks;
    private final SeatingClaimRepository claims;
    private final SeatingCountStockRepository countStock;
    private final EventServiceClient events;
    private final SeatServiceClient seats;
    private final String internalToken;
    private final boolean enabled;

    public SeatingPublicView(SeatingPlanRepository plans, SeatingPlanBlockRepository blocks,
                             SeatingClaimRepository claims, SeatingCountStockRepository countStock,
                             EventServiceClient events, SeatServiceClient seats,
                             @Value("${innbucks.internal-api-token:}") String internalToken,
                             @Value("${bookings.seating.enabled:true}") boolean enabled) {
        this.plans = plans;
        this.blocks = blocks;
        this.claims = claims;
        this.countStock = countStock;
        this.events = events;
        this.seats = seats;
        this.internalToken = internalToken;
        this.enabled = enabled;
    }

    // ---- What comes back ---------------------------------------------------

    @Schema(name = "PublicSeatingPlan", description = "Which ticket type sells where on the event's seating map.")
    public record PublicPlan(
            UUID eventId,
            @Schema(description = "The approved map version; read the map at mapPath (public, cached for a year).")
            UUID layoutVersionId,
            @Schema(example = "/seating-layouts/approved/9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d")
            String mapPath,
            @Schema(description = "The event's sale status, as event-service reports it.", example = "ON_SALE")
            String salesStatus,
            List<PublicBlock> blocks,
            @Schema(description = "A colour per ticket type (category id to #rrggbb), as the organizer set them "
                    + "(TIC-133). Empty when none are set: fall back to your own palette.",
                    example = "{\"8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11\":\"#3b82f6\"}")
            Map<UUID, String> categoryColours,
            @Schema(description = "This event's own features (TIC-141): its stage, screens and the like, drawn "
                    + "with the map's own features (which are on the map at mapPath). Empty when none.")
            List<PlanFeature> features) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PublicBlock(
            UUID blockId,
            UUID categoryId,
            @Schema(description = "The ticket type's name; absent when seat-service could not be asked.")
            String ticketType,
            String sectionCode,
            @Schema(description = "SECTION (the whole section), ROWS, SEATS or UNITS.")
            String kind,
            @Schema(description = "BY_SEAT (each ticket gets a named seat or unit) or BY_COUNT (standing, unreserved).")
            String sellMode,
            @Schema(description = "ROWS: the row labels; SEATS: the seat keys; UNITS: the unit codes. "
                    + "Absent for SECTION (the whole section).")
            List<String> places,
            @Schema(description = "A standing zone's name (TIC-141), e.g. \"Golden Circle\"; absent when none.")
            String zoneName,
            @Schema(description = "A standing zone's outline, inside its section (TIC-141); absent when none. "
                    + "Draw it over the section.")
            List<SeatingMapContent.Point> zoneShape) {
    }

    @Schema(name = "SeatingAvailability", description = "Per block: a level, the current price and the taken seats.")
    public record Availability(
            UUID eventId,
            String salesStatus,
            @Schema(description = "Poll no more often than this.", example = "10")
            int pollSeconds,
            List<BlockAvailability> blocks) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record BlockAvailability(
            UUID blockId,
            UUID categoryId,
            String sectionCode,
            String sellMode,
            @Schema(description = "AVAILABLE, FEW_LEFT, SOLD_OUT or NOT_ON_SALE.")
            Level level,
            @Schema(description = "What a ticket of this type costs now (its open price tier, else the full "
                    + "price); absent when seat-service could not be asked.", example = "150.00")
            BigDecimal currentPrice,
            @Schema(description = "The open price tier's name; absent at the full price.", example = "Early bird")
            String priceTierName,
            @Schema(description = "BY_SEAT blocks only: seats held for a booking being paid.")
            List<String> held,
            @Schema(description = "BY_SEAT blocks only: seats sold.")
            List<String> sold,
            @Schema(description = "BY_SEAT blocks only: seats the organizer keeps off sale.")
            List<String> unavailable) {
    }

    // ---- The reads ---------------------------------------------------------

    public PublicPlan plan(UUID eventId) {
        EventSalesWindowDTO window = publishedEvent(eventId);
        SeatingPlan plan = publishedPlan(eventId);
        Map<UUID, CategoryLookupDTO> types = ticketTypes(eventId);
        List<PublicBlock> out = new ArrayList<>();
        for (SeatingPlanBlock b : blocks.findByPlanIdOrderByPosition(plan.getId())) {
            CategoryLookupDTO type = types.get(b.getCategoryId());
            out.add(new PublicBlock(b.getId(), b.getCategoryId(), type == null ? null : type.getName(),
                    b.getSectionCode(), b.getKind().name(), b.getSellMode().name(),
                    b.getPlaces() == null ? null : List.copyOf(b.getPlaces()), b.getZoneName(), b.getZoneShape()));
        }
        return new PublicPlan(eventId, plan.getLayoutVersionId(),
                "/seating-layouts/approved/" + plan.getLayoutVersionId(), window.getStatus(), out,
                plan.getCategoryColours() == null ? Map.of() : plan.getCategoryColours(),
                plan.getFeatures() == null ? List.of() : plan.getFeatures());
    }

    public Availability availability(UUID eventId) {
        EventSalesWindowDTO window = publishedEvent(eventId);
        SeatingPlan plan = publishedPlan(eventId);
        Map<UUID, CategoryLookupDTO> types = ticketTypes(eventId);
        boolean typesKnown = !types.isEmpty();
        boolean onSale = EventSalesWindowDTO.ON_SALE.equals(window.getStatus());

        List<SeatingPlanBlock> planBlocks = blocks.findByPlanIdOrderByPosition(plan.getId());
        Map<UUID, SeatingCountStock> counts = countStock.findByEventId(eventId).stream()
                .collect(Collectors.toMap(SeatingCountStock::getBlockId, Function.identity()));
        Map<UUID, List<ClaimState>> taken = claims.statesOnEvent(eventId).stream()
                .collect(Collectors.groupingBy(ClaimState::blockId));

        List<BlockAvailability> out = new ArrayList<>(planBlocks.size());
        for (SeatingPlanBlock b : planBlocks) {
            CategoryLookupDTO type = types.get(b.getCategoryId());
            int free;
            List<String> held = null;
            List<String> sold = null;
            List<String> unavailable = null;
            if (b.isCountBlock()) {
                SeatingCountStock s = counts.get(b.getId());
                free = s == null ? 0 : Math.max(0, s.getCapacity() - s.getSold() - s.getHeld());
            } else {
                held = new ArrayList<>();
                sold = new ArrayList<>();
                unavailable = new ArrayList<>();
                for (ClaimState c : taken.getOrDefault(b.getId(), List.of())) {
                    switch (c.status()) {
                        case HELD -> held.add(c.placeKey());
                        case SOLD -> sold.add(c.placeKey());
                        case BLOCKED -> unavailable.add(c.placeKey());
                    }
                }
                held.sort(null);
                sold.sort(null);
                unavailable.sort(null);
                free = Math.max(0, b.getPlaceCount() - held.size() - sold.size() - unavailable.size());
            }
            Level level = !onSale || (typesKnown && type == null) ? Level.NOT_ON_SALE
                    : level(free, b.getPlaceCount());
            out.add(new BlockAvailability(b.getId(), b.getCategoryId(), b.getSectionCode(), b.getSellMode().name(),
                    level, type == null ? null : type.getCurrentPrice(),
                    type == null ? null : type.getCurrentTierName(), held, sold, unavailable));
        }
        return new Availability(eventId, window.getStatus(), POLL_SECONDS, out);
    }

    /** A block's level from its free places: never an exact count. */
    static Level level(int free, int places) {
        if (free <= 0) {
            return Level.SOLD_OUT;
        }
        if (free <= FEW_LEFT || (long) free * 10 <= places) {
            return Level.FEW_LEFT;
        }
        return Level.AVAILABLE;
    }

    // ---- Helpers -----------------------------------------------------------

    /** The event, when it is published; 404 when not (or unknown), 503 when event-service can't say. */
    private EventSalesWindowDTO publishedEvent(UUID eventId) {
        if (!enabled) {
            throw notFound();
        }
        ApiResult<EventSalesWindowDTO> answer;
        try {
            answer = events.salesWindow(eventId, internalToken);
        } catch (RuntimeException e) {
            log.warn("Public seating read could not ask event-service eventId={} error={}", eventId, e.toString());
            throw unavailable();
        }
        EventSalesWindowDTO window = answer == null ? null : answer.getData();
        if (window == null || window.getStatus() == null) {
            throw unavailable();
        }
        if (EventSalesWindowDTO.NOT_FOUND.equals(window.getStatus())
                || EventSalesWindowDTO.NOT_PUBLISHED.equals(window.getStatus())) {
            throw notFound();
        }
        return window;
    }

    private SeatingPlan publishedPlan(UUID eventId) {
        return plans.findByEventId(eventId)
                .filter(p -> p.getStatus() == SeatingPlanStatus.PUBLISHED)
                .orElseThrow(SeatingPublicView::notFound);
    }

    /** The event's ticket types by id, best-effort: empty when seat-service can't be asked. */
    private Map<UUID, CategoryLookupDTO> ticketTypes(UUID eventId) {
        try {
            List<CategoryLookupDTO> list = Optional.ofNullable(seats.categoriesForEvent(eventId))
                    .map(ApiResult::getData).orElse(List.of());
            Map<UUID, CategoryLookupDTO> out = new HashMap<>();
            for (CategoryLookupDTO c : list) {
                if (c != null && c.getSeatCategoryId() != null) {
                    out.put(c.getSeatCategoryId(), c);
                }
            }
            return out;
        } catch (RuntimeException e) {
            log.warn("Public seating read could not ask seat-service eventId={} error={}", eventId, e.toString());
            return Map.of();
        }
    }

    private static NotFoundException notFound() {
        return new NotFoundException("Seating plan not found");
    }

    private static DependencyUnavailableException unavailable() {
        return new DependencyUnavailableException(
                "We couldn't load the seating plan just now. Please try again in a moment.");
    }
}
