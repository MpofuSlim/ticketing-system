package com.innbucks.bookingservice.seating;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What the seating plan endpoints take and answer (TIC-36). */
public final class SeatingPlanDtos {

    private SeatingPlanDtos() {
    }

    @Schema(name = "SeatingPlanBlockRequest")
    public record BlockRequest(
            @Schema(description = "Optional. A block the plan already has, kept with its sales. Leave it out for a "
                    + "new block.", example = "c1d2e3f4-a5b6-4c7d-8e9f-0a1b2c3d4e5f") UUID id,
            @Schema(description = "Required. The ticket type (seat category) it sells.",
                    example = "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11") UUID categoryId,
            @Schema(description = "Required. SECTION, ROWS, SEATS or UNITS.", example = "ROWS") PlanBlockKind kind,
            @Schema(description = "Optional. BY_SEAT or BY_COUNT. Left out: BY_COUNT on a standing section, "
                    + "BY_SEAT elsewhere. Only a seated section may choose (BY_COUNT = unreserved seating).",
                    example = "BY_SEAT") SellMode sellMode,
            @Schema(description = "Required. The section's code on the map.", example = "N1") String sectionCode,
            @Schema(description = "Conditional: required for ROWS, and only for ROWS. Row labels.",
                    example = "[\"A\",\"B\"]") List<String> rows,
            @Schema(description = "Conditional: required for SEATS, and only for SEATS. Seat keys.",
                    example = "[\"N1:C:1\",\"N1:C:2\"]") List<String> seats,
            @Schema(description = "Conditional: required for UNITS, and only for UNITS. Unit codes.",
                    example = "[\"T1\"]") List<String> units,
            @Schema(description = "Optional, standing sections only: places this block sells. Left out: the whole "
                    + "section.", example = "300") Integer capacity,
            @Schema(description = "Optional, standing sections only (TIC-141): the zone's name, 1 to 100 "
                    + "characters.", example = "Golden Circle") String zoneName,
            @Schema(description = "Optional, standing sections only (TIC-141): the zone's outline, 3 to 200 points "
                    + "from 0 to 1, inside the section's outline.") List<SeatingMapContent.Point> zoneShape) {

        public BlockRequest(UUID id, UUID categoryId, PlanBlockKind kind, SellMode sellMode, String sectionCode,
                            List<String> rows, List<String> seats, List<String> units, Integer capacity) {
            this(id, categoryId, kind, sellMode, sectionCode, rows, seats, units, capacity, null, null);
        }

        PlanRequest.Block toBlock() {
            return new PlanRequest.Block(id, categoryId, kind, sectionCode, rows, seats, units, capacity, sellMode,
                    zoneName, zoneShape);
        }
    }

    @Schema(name = "SeatingPlanRequest")
    public record PlanBody(
            @Schema(description = "Conditional: required to change a plan (the revision you loaded); left out "
                    + "for an event's first plan.", example = "3") Long revision,
            @Schema(description = "Required. The APPROVED seating layout version to sell on.",
                    example = "9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d") UUID layoutVersionId,
            @Schema(description = "Required. The blocks, in order.") List<BlockRequest> blocks,
            @Schema(description = "Optional. A colour per ticket type on the plan: category id to #rrggbb "
                    + "(TIC-133). Left out, the plan keeps its colours; {} removes them all.",
                    example = "{\"8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11\":\"#3b82f6\"}")
            Map<UUID, String> categoryColours,
            @Schema(description = "Optional (TIC-141): this event's own features, e.g. its stage. Left out, the "
                    + "plan keeps its features; [] removes them all.") List<PlanFeature> features) {

        public PlanBody(Long revision, UUID layoutVersionId, List<BlockRequest> blocks) {
            this(revision, layoutVersionId, blocks, null, null);
        }

        public PlanBody(Long revision, UUID layoutVersionId, List<BlockRequest> blocks,
                        Map<UUID, String> categoryColours) {
            this(revision, layoutVersionId, blocks, categoryColours, null);
        }

        PlanRequest toRequest() {
            return new PlanRequest(layoutVersionId, blocks == null ? null
                    : blocks.stream().map(b -> b == null ? null : b.toBlock()).toList(), categoryColours, features);
        }
    }

    @Schema(name = "SeatingPlanBlock")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record BlockView(UUID id, int position, UUID categoryId, PlanBlockKind kind, SellMode sellMode,
                            String sectionCode, List<String> rows, List<String> seats, List<String> units,
                            Integer capacity,
                            @Schema(description = "How many places it sells.") int placeCount,
                            @Schema(description = "How many are held, sold or kept off sale.") long placesTaken,
                            @Schema(description = "A standing zone's name (TIC-141); absent when none.")
                            String zoneName,
                            @Schema(description = "A standing zone's outline (TIC-141); absent when none.")
                            List<SeatingMapContent.Point> zoneShape) {

        static BlockView of(SeatingPlanBlock b, long taken) {
            List<String> places = b.getPlaces();
            return new BlockView(b.getId(), b.getPosition(), b.getCategoryId(), b.getKind(), b.getSellMode(),
                    b.getSectionCode(),
                    b.getKind() == PlanBlockKind.ROWS ? places : null,
                    b.getKind() == PlanBlockKind.SEATS ? places : null,
                    b.getKind() == PlanBlockKind.UNITS ? places : null,
                    b.getCapacity(), b.getPlaceCount(), taken, b.getZoneName(), b.getZoneShape());
        }
    }

    @Schema(name = "SeatingPlan")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PlanView(UUID eventId, UUID planId, UUID layoutVersionId, long revision,
                           @Schema(description = "DRAFT or PUBLISHED. Buyers see and book only a published plan "
                                   + "(TIC-37).", example = "PUBLISHED") SeatingPlanStatus status,
                           @Schema(description = "When it was published; absent on a draft.")
                           LocalDateTime publishedAt,
                           @Schema(description = "Who published it. Staff only.") String publishedBy,
                           @Schema(description = "A series date whose plan someone changed: \"apply to dates\" "
                                   + "keeps it.") boolean ownEdits,
                           @Schema(description = "The series template it was copied from.") UUID copiedFromEventId,
                           int totalPlaces, LocalDateTime updatedAt, String updatedBy, List<BlockView> blocks,
                           @Schema(description = "A colour per ticket type: category id to #rrggbb (TIC-133). "
                                   + "Empty when none are set.") Map<UUID, String> categoryColours,
                           @Schema(description = "This event's own features (TIC-141). Empty when none.")
                           List<PlanFeature> features) {

        static PlanView of(SeatingPlanService.PlanView view, boolean staff) {
            SeatingPlan p = view.plan();
            return new PlanView(p.getEventId(), p.getId(), p.getLayoutVersionId(), p.getRevision(), p.getStatus(),
                    p.getPublishedAt(), staff ? p.getPublishedBy() : null, p.isOwnEdits(),
                    p.getCopiedFromEventId(), view.totalPlaces(), p.getUpdatedAt(),
                    staff ? p.getUpdatedBy() : null,
                    view.blocks().stream()
                            .map(b -> BlockView.of(b, view.takenByBlock().getOrDefault(b.getId(), 0L))).toList(),
                    p.getCategoryColours() == null ? Map.of() : p.getCategoryColours(),
                    p.getFeatures() == null ? List.of() : p.getFeatures());
        }
    }

    @Schema(name = "SeatingPlanPublishRequest")
    public record PublishBody(
            @Schema(description = "Optional, a series template only: also publish every date's plan. Default "
                    + "false.", example = "true") Boolean dates) { }

    @Schema(name = "SeatingPlanDatePublishOutcome")
    public record DatePublishOutcome(UUID eventId, SeatingPlanService.PublishOutcome outcome) { }

    @Schema(name = "SeatingPlanPublishResult")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PublishView(PlanView plan,
                              @Schema(description = "Each date's outcome; absent unless dates was true.")
                              List<DatePublishOutcome> dates) { }

    @Schema(name = "SeatingPlanCheck")
    public record CheckView(int totalPlaces, Integer eventCapacity, Map<UUID, Integer> placesByCategory) { }

    @Schema(name = "SeatingPlanDateOutcome")
    public record DateOutcome(UUID eventId, SeatingPlanService.CopyOutcome outcome) { }

    @Schema(name = "SeatingPlanApplyResult")
    public record ApplyView(UUID templateEventId, List<DateOutcome> dates) { }

    /** booking-service's answer to event-service: how many places an event's plan sells. */
    public record PlacesView(UUID eventId, boolean hasPlan, Integer places) { }

    /** An event whose seating plan is published, and the approved map it sells on (TIC-45). */
    public record PublishedMap(UUID eventId, UUID layoutVersionId) { }

    /** One ticket type a seating plan sells: its places and how many are taken (TIC-38). */
    public record CategorySeating(UUID categoryId, long places, long taken) { }

    public record CopyBody(UUID templateEventId, UUID dateEventId, Map<UUID, UUID> categoryIds) { }

    public record CopyView(SeatingPlanService.CopyOutcome outcome) { }
}
