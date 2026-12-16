package com.innbucks.eventservice.service;

import com.innbucks.eventservice.client.BookingGateway;
import com.innbucks.eventservice.client.BookingNotificationGateway;
import com.innbucks.eventservice.client.OrganizerGateway;
import com.innbucks.eventservice.client.OrganizerNotificationGateway;
import com.innbucks.eventservice.client.SeatCategoryGateway;
import com.innbucks.eventservice.dto.*;
import com.innbucks.eventservice.entity.Event;
import com.innbucks.eventservice.entity.EventCategory;
import com.innbucks.eventservice.entity.EventSalesWindowChange;
import com.innbucks.eventservice.entity.Location;
import com.innbucks.eventservice.exception.BadRequestException;
import com.innbucks.eventservice.exception.ConflictException;
import com.innbucks.eventservice.exception.ForbiddenException;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.exception.ServiceUnavailableException;
import com.innbucks.eventservice.mapper.EventMapper;
import com.innbucks.eventservice.repository.EventRepository;
import com.innbucks.eventservice.util.HtmlSanitizer;
import com.innbucks.eventservice.cache.EventSnapshot;
import com.innbucks.eventservice.cache.PublicEventCatalog;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
@Slf4j
public class EventService {

    static final String NO_BANNER = "Please choose an image to upload.";
    private static final long MAX_BANNER_BYTES = 10L * 1024 * 1024; // 10 MB
    // GIF is deliberately NOT accepted: banners are static marketing images and
    // animated GIFs are rejected as a product decision — don't re-add it here
    // without also restoring the GIF magic-byte branch in isSupportedImageSignature.
    private static final Set<String> ALLOWED_BANNER_CONTENT_TYPES = Set.of(
            "image/jpeg", "image/png", "image/webp"
    );

    // OWASP A03: allowlist of sortable properties = exactly the persistent
    // fields of the Event entity. A sortBy outside this set is rejected with a
    // clean 400 instead of leaking a 500 PropertyReferenceException (which also
    // enables entity field-name enumeration). Every property sortable today
    // stays sortable, so this is invisible to legitimate callers.
    private static final Set<String> SORTABLE_FIELDS = Set.of(
            "eventId", "tenantUserUuid", "title", "description", "venue", "country",
            "category", "location", "startDateTime", "endDateTime", "totalCapacity",
            "availableTickets", "bannerContentType", "version",
            "deleted", "active", "rejected", "createdAt", "updatedAt"
    );

    // Matches the controllers' @RequestParam(defaultValue = "startDateTime").
    // Used when sortBy arrives null/blank (e.g. an explicit "?sortBy=") so a
    // null/blank property is never handed to Sort.by.
    private static final String DEFAULT_SORT_FIELD = "startDateTime";

    private final EventRepository eventRepository;
    /** Turns the market-local wall-clock an organizer types into the UTC value
     *  the zone-less start/end columns are contracted to hold. */
    private final com.innbucks.eventservice.config.MarketTimeZone marketTimeZone;
    private final EventMapper eventMapper;
    private final SeatCategoryGateway seatCategoryGateway;
    private final BookingGateway bookingGateway;
    private final OrganizerGateway organizerGateway;
    private final BookingNotificationGateway bookingNotificationGateway;
    private final OrganizerNotificationGateway organizerNotificationGateway;
    /** The anonymous-branch list cache. Every event write below clears it;
     *  see {@link PublicEventCatalog} for what is cached and how stale it can be. */
    private final PublicEventCatalog publicEventCatalog;

    @org.springframework.beans.factory.annotation.Autowired
    public EventService(EventRepository eventRepository,
                        com.innbucks.eventservice.config.MarketTimeZone marketTimeZone,
                        EventMapper eventMapper,
                        SeatCategoryGateway seatCategoryGateway,
                        BookingGateway bookingGateway,
                        OrganizerGateway organizerGateway,
                        BookingNotificationGateway bookingNotificationGateway,
                        OrganizerNotificationGateway organizerNotificationGateway,
                        PublicEventCatalog publicEventCatalog) {
        this.eventRepository = eventRepository;
        this.marketTimeZone = marketTimeZone;
        this.eventMapper = eventMapper;
        this.seatCategoryGateway = seatCategoryGateway;
        this.bookingGateway = bookingGateway;
        this.organizerGateway = organizerGateway;
        this.bookingNotificationGateway = bookingNotificationGateway;
        this.organizerNotificationGateway = organizerNotificationGateway;
        this.publicEventCatalog = publicEventCatalog;
    }

    /** Terms and booking questions (V16); absent in hand-built tests, which then neither save nor show them. */
    private EventTermsAndQuestions termsAndQuestions;

    /**
     * The record of who set or moved a sales window, and when (V22); absent in
     * hand-built tests, which then record nothing and cannot read it.
     */
    private com.innbucks.eventservice.repository.EventSalesWindowChangeRepository salesWindowChanges;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSalesWindowChanges(
            com.innbucks.eventservice.repository.EventSalesWindowChangeRepository salesWindowChanges) {
        this.salesWindowChanges = salesWindowChanges;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTermsAndQuestions(EventTermsAndQuestions termsAndQuestions) {
        this.termsAndQuestions = termsAndQuestions;
    }

    /** The organizer's Child and Infant age limits (TIC-75); absent in hand-built tests, which then show none. */
    private FareAgeLimitsService fareAgeLimits;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFareAgeLimits(FareAgeLimitsService fareAgeLimits) {
        this.fareAgeLimits = fareAgeLimits;
    }

    /** The review step (V17); absent in hand-built tests, which then publish as with the step off. */
    private EventReviewPolicy reviewPolicy;
    /** Tells the event-review staff (V17); absent in hand-built tests. */
    private com.innbucks.eventservice.client.StaffNotificationGateway staffNotificationGateway;
    /**
     * The write phase of publish / approve / reject, so their notices and the
     * booking-service count run after it commits, with no connection held.
     * Absent in hand-built tests, which run the phase inline.
     */
    private org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReviewPolicy(EventReviewPolicy reviewPolicy) {
        this.reviewPolicy = reviewPolicy;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setStaffNotificationGateway(
            com.innbucks.eventservice.client.StaffNotificationGateway staffNotificationGateway) {
        this.staffNotificationGateway = staffNotificationGateway;
    }

    /** Recurring series (V24); absent in hand-built tests, where no event is a template. */
    private SeriesTemplates seriesTemplates;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSeriesTemplates(SeriesTemplates seriesTemplates) {
        this.seriesTemplates = seriesTemplates;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTransactionTemplate(
            org.springframework.transaction.support.TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    /** No list cache: every public listing reads Postgres. */
    public EventService(EventRepository eventRepository,
                        com.innbucks.eventservice.config.MarketTimeZone marketTimeZone,
                        EventMapper eventMapper,
                        SeatCategoryGateway seatCategoryGateway,
                        BookingGateway bookingGateway,
                        OrganizerGateway organizerGateway,
                        BookingNotificationGateway bookingNotificationGateway,
                        OrganizerNotificationGateway organizerNotificationGateway) {
        this(eventRepository, marketTimeZone, eventMapper, seatCategoryGateway, bookingGateway,
                organizerGateway, bookingNotificationGateway, organizerNotificationGateway,
                PublicEventCatalog.uncached(eventMapper));
    }

    public Page<EventResponseDTO> getAllActiveEvents(
            LocalDateTime from,
            LocalDateTime to,
            String venue,
            int page,
            int size,
            String sortBy
    ) {
        log.debug("Fetching active events from={} to={} venue={} page={} size={} sortBy={}",
                from, to, venue, page, size, sortBy);
        // Published events only for this anonymous listing: active=true, not
        // admin-rejected, not ended. Drafts / admin-rejected events must never
        // surface publicly — organizers see their own via GET /events/my.
        // Same query as getActiveOnlyEvents with no country/category filter,
        // so the two share cache entries.
        return getActiveOnlyEvents(from, to, venue, null, null, page, size, sortBy);
    }

    /** Nulls organizer-internal identifiers before a response leaves an
     *  anonymous-reachable endpoint. {@code tenantUserUuid} is the organizer's
     *  stable cross-service user id (used fleet-wide for ownership checks); it
     *  must not be broadcast to the public, where it enables organizer
     *  enumeration/correlation. Authenticated owner/admin listings keep it. */
    private Page<EventResponseDTO> stripInternalIds(Page<EventResponseDTO> page) {
        page.getContent().forEach(EventService::stripInternalIds);
        return page;
    }

    /** Also the review fields (V17): staff's notes and dates are the organizer's business, not the public's. */
    private static EventResponseDTO stripInternalIds(EventResponseDTO dto) {
        dto.setTenantUserUuid(null);
        dto.setReviewStatus(null);
        dto.setSubmittedAt(null);
        dto.setApprovedAt(null);
        dto.setRejectionReason(null);
        dto.setCancelledBy(null);
        return dto;
    }

    public Page<EventResponseDTO> getActiveOnlyEvents(
            LocalDateTime from,
            LocalDateTime to,
            String venue,
            String country,
            EventCategory category,
            int page,
            int size,
            String sortBy
    ) {
        String sort = sortField(sortBy);
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.ASC, sort));
        log.debug("Fetching active=true events from={} to={} venue={} country={} category={} page={} size={} sortBy={}",
                from, to, venue, country, category, page, size, sortBy);
        // The page itself (which events, in what order) is cached per query;
        // availability and organizer details are attached fresh below.
        Page<EventSnapshot> events = publicEventCatalog.page(
                PublicEventCatalog.PageKey.active(from, to, venue, country, category, page, size, sort),
                pageable,
                () -> {
                    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
                    return category == null
                            ? eventRepository.findAllActiveOnly(from, to, venue, country, now, pageable)
                            : eventRepository.findAllActiveOnlyByCategory(from, to, venue, country, category, now, pageable);
                },
                this::seriesDateCounts);
        return stripInternalIds(enrichSnapshots(events));
    }

    /**
     * List the events owned by a single organizer. SUPER_ADMIN should call
     * {@link #getAllActiveEvents} instead — they see everything. Keyed on
     * the stable {@code tenantUserUuid} (was the organizer's email under
     * the old tenant-id pattern); pre-V6 rows whose {@code tenant_user_uuid}
     * hasn't been backfilled yet are invisible here until the runner
     * catches them up.
     */
    public Page<EventResponseDTO> getMyEvents(
            UUID tenantUserUuid,
            LocalDateTime from,
            LocalDateTime to,
            String venue,
            int page,
            int size,
            String sortBy
    ) {
        return getMyEvents(tenantUserUuid, from, to, venue, null, page, size, sortBy);
    }

    /**
     * The organizer's own events, optionally only those whose
     * {@link SalesStatus} is {@code salesStatus} right now (null = all). The
     * filter runs in the query (the same rule in SQL), so every page of the
     * answer is filtered, not just the first.
     */
    public Page<EventResponseDTO> getMyEvents(
            UUID tenantUserUuid,
            LocalDateTime from,
            LocalDateTime to,
            String venue,
            SalesStatus salesStatus,
            int page,
            int size,
            String sortBy
    ) {
        Pageable pageable = PageRequest.of(page, size, ascendingSort(sortBy));
        log.debug("Fetching events for tenantUserUuid={} from={} to={} venue={} salesStatus={} page={} size={} sortBy={}",
                tenantUserUuid, from, to, venue, salesStatus, page, size, sortBy);
        Page<Event> events = salesStatus == null
                ? eventRepository.findByTenantUserUuid(tenantUserUuid, from, to, venue, pageable)
                : eventRepository.findByTenantUserUuidAndSalesStatus(tenantUserUuid, from, to, venue,
                        salesStatus.name(), LocalDateTime.now(ZoneOffset.UTC), pageable);
        return enrichWithAvailability(events);
    }

    /**
     * Same as {@link #getMyEvents} but additionally filters {@code active=true}.
     * Used so an EVENT_ORGANIZER hitting the public {@code /events/active}
     * listing only sees their own bookable events.
     */
    public Page<EventResponseDTO> getMyActiveEvents(
            UUID tenantUserUuid,
            LocalDateTime from,
            LocalDateTime to,
            String venue,
            String country,
            EventCategory category,
            int page,
            int size,
            String sortBy
    ) {
        Pageable pageable = PageRequest.of(page, size, ascendingSort(sortBy));
        log.debug("Fetching active events for tenantUserUuid={} from={} to={} venue={} country={} category={} page={} size={} sortBy={}",
                tenantUserUuid, from, to, venue, country, category, page, size, sortBy);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        Page<Event> events = category == null
                ? eventRepository.findByTenantUserUuidActiveOnly(tenantUserUuid, from, to, venue, country, now, pageable)
                : eventRepository.findByTenantUserUuidActiveOnlyByCategory(tenantUserUuid, from, to, venue, country, category, now, pageable);
        return enrichWithAvailability(events);
    }

    /**
     * SUPER_ADMIN's fleet-wide listing of events flagged {@code active=false} —
     * the inactive listing behind {@code GET /events/inactive}. Mirrors
     * {@link #getActiveOnlyEvents} but intentionally includes events that have
     * already ended (no {@code endDateTime > now} cutoff) and admin-rejected
     * events (which are always {@code active=false}), so an admin can find a
     * rejected event here to approve it.
     */
    public Page<EventResponseDTO> getInactiveOnlyEvents(
            LocalDateTime from,
            LocalDateTime to,
            String venue,
            String country,
            EventCategory category,
            int page,
            int size,
            String sortBy
    ) {
        Pageable pageable = PageRequest.of(page, size, ascendingSort(sortBy));
        log.debug("Fetching active=false events from={} to={} venue={} country={} category={} page={} size={} sortBy={}",
                from, to, venue, country, category, page, size, sortBy);
        Page<Event> events = category == null
                ? eventRepository.findAllInactiveOnly(from, to, venue, country, pageable)
                : eventRepository.findAllInactiveOnlyByCategory(from, to, venue, country, category, pageable);
        return enrichWithAvailability(events);
    }

    /**
     * The staff review queue (V17): every event awaiting a decision, oldest
     * submission first, with the organizer's details. Empty while the review
     * step is off (nothing is submitted then).
     */
    public Page<EventResponseDTO> getReviewQueue(int page, int size) {
        return enrichWithAvailability(eventRepository.findAwaitingReview(PageRequest.of(page, size)));
    }

    /**
     * Same as {@link #getInactiveOnlyEvents} but scoped to a single organizer,
     * so an EVENT_ORGANIZER hitting {@code /events/inactive} only sees their
     * own inactive events.
     */
    public Page<EventResponseDTO> getMyInactiveEvents(
            UUID tenantUserUuid,
            LocalDateTime from,
            LocalDateTime to,
            String venue,
            String country,
            EventCategory category,
            int page,
            int size,
            String sortBy
    ) {
        Pageable pageable = PageRequest.of(page, size, ascendingSort(sortBy));
        log.debug("Fetching inactive events for tenantUserUuid={} from={} to={} venue={} country={} category={} page={} size={} sortBy={}",
                tenantUserUuid, from, to, venue, country, category, page, size, sortBy);
        Page<Event> events = category == null
                ? eventRepository.findByTenantUserUuidInactiveOnly(tenantUserUuid, from, to, venue, country, pageable)
                : eventRepository.findByTenantUserUuidInactiveOnlyByCategory(tenantUserUuid, from, to, venue, country, category, pageable);
        return enrichWithAvailability(events);
    }

    public EventResponseDTO getEventById(UUID eventId) {
        log.debug("Fetching event eventId={}", eventId);
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> {
                    log.warn("Event not found eventId={}", eventId);
                    return new NotFoundException("Event not found");
                });
        // Published events are visible to anyone by UUID. A draft (active=false,
        // e.g. freshly created and pending approval) or admin-rejected event is
        // served ONLY to its owning organizer or a SUPER_ADMIN — anyone else,
        // including anonymous callers, gets 404 so it can't be read by guessing/
        // harvesting the UUID.
        boolean owner = callerMayViewUnpublished(event);
        boolean published = publiclyVisible(event);
        if (!published && !owner) {
            log.warn("Rejecting access to non-published event eventId={} active={} rejected={}",
                    eventId, event.isActive(), event.isRejected());
            throw new NotFoundException("Event not found");
        }
        // The row above is read live on every call: it is what decides whether
        // a draft or rejected event is visible, and that is never cached. The
        // seat-category layout may come from a short-lived cache for the
        // public, but the owner / platform staff always see seat-service live,
        // so an organizer building a seat map sees each change at once.
        EventResponseDTO response = toDtoWithAvailability(event, fetchActiveCounts(eventId));
        attachOrganizer(response, event, resolveOrganizers(List.of(event)));
        response.setSeatCategories(owner
                ? seatCategoryGateway.fetchForEventUncached(eventId)
                : seatCategoryGateway.fetchForEvent(eventId));
        // The same answer the lists give. For the public it comes from the
        // layout fetchForEvent just cached; it is still worked out now.
        response.setPriceFrom(priceFrom(Collections.singletonMap(eventId, zwgPricingOf(event))).get(eventId));
        response.setSeatingMap(seatingMaps(List.of(eventId)).get(eventId));
        // What checkout must show (V16): the current terms text and the
        // questions. Read live, like the row; the detail is the one response
        // that carries them.
        if (termsAndQuestions != null) {
            response.setTermsText(termsAndQuestions.currentText(event));
            response.setBookingQuestions(termsAndQuestions.questions(eventId));
        }
        // Who counts as a child or an infant for this organizer's fares
        // (TIC-75). Read live; always present here, defaults included.
        if (fareAgeLimits != null) {
            response.setFareAgeLimits(fareAgeLimits.forEventPage(event.getTenantUserUuid()));
        }
        // Keep the organizer's internal id for the owner/admin who act on it;
        // strip it for anonymous/other-organizer (public) consumption.
        return owner ? response : stripInternalIds(response);
    }

    /**
     * How many published, not-yet-ended events these organizers have (deleted
     * and rejected excluded). user-service refuses to suspend a business's
     * ticketing while this is above zero (owner decision, 2026-11-03).
     */
    @Transactional(readOnly = true)
    public long liveEventCount(Collection<UUID> organizers) {
        if (organizers == null || organizers.isEmpty()) {
            return 0;
        }
        return eventRepository.countLiveByOrganizers(organizers, LocalDateTime.now(ZoneOffset.UTC));
    }

    /**
     * Internal (service-to-service) lookup: the event WITH {@code tenantUserUuid}
     * intact. The public by-id endpoint strips that field for anonymous callers
     * (organizer enumeration, A01) — which is exactly what a sibling service's
     * server-side call is, so booking-service's ownership checks and its tenant
     * capture at booking creation read through this endpoint instead. Trusted
     * callers also see draft/rejected events: an ownership check must keep
     * working after an event is unpublished. No availability enrichment or
     * organizer/seat-category resolution — internal consumers only read the
     * entity's own fields.
     */
    public EventResponseDTO getEventInternal(UUID eventId) {
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> {
                    log.warn("Internal lookup: event not found eventId={}", eventId);
                    return new NotFoundException("Event not found");
                });
        return eventMapper.toDTO(event);
    }

    /**
     * The ids of events whose END fell inside {@code [from, to)} — the set
     * booking-service bills commission on for that period, now that an organizer
     * is invoiced after their event has run rather than in whatever month the
     * tickets happened to sell.
     *
     * <p>Ids only, deliberately. The caller needs nothing else — it already
     * holds the bookings — and returning full events would put every organizer's
     * unpublished drafts on an S2S response for no reason.
     *
     * <p>The bounds arrive as UTC, matching how {@code end_date_time} is stored
     * (see the timestamps rule); no market-offset conversion happens here,
     * because both ends of this call are servers rather than a screen.
     */
    @Transactional(readOnly = true)
    public List<UUID> eventIdsEndedBetween(LocalDateTime from, LocalDateTime to) {
        List<UUID> ids = eventRepository.findEventIdsEndedBetween(from, to);
        log.info("Internal lookup: {} event(s) ended in [{}, {})", ids.size(), from, to);
        return ids;
    }

    /**
     * Whether the current caller may view an UNPUBLISHED (draft or admin-rejected)
     * event: the owning organizer (JWT {@code organizerUuid} == the event's
     * {@code tenantUserUuid}) or a SUPER_ADMIN. Anonymous callers and other
     * organizers may not — the public by-id / banner endpoints 404 for them.
     */
    /**
     * True when the caller may publish an event they do not own — SUPER_ADMIN,
     * or a PRODUCT_MANAGER acting on their approve/publish remit. Deliberately
     * NOT the whole platform-staff set: PRODUCT_OFFICER is read-only.
     */
    private boolean callerMayPublishAnyEvent() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder
                        .getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return false;
        }
        return auth.getAuthorities().stream().anyMatch(a ->
                "ROLE_SUPER_ADMIN".equals(a.getAuthority())
                        || "ROLE_PRODUCT_MANAGER".equals(a.getAuthority()));
    }

    private boolean callerMayViewUnpublished(Event event) {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder
                        .getContext().getAuthentication();
        if (auth == null) {
            return false;
        }
        // Platform staff, not just SUPER_ADMIN: a PRODUCT_MANAGER who can
        // approve an event must be able to OPEN it while it is still
        // unpublished, and a PRODUCT_OFFICER's remit is reviewing events.
        if (com.innbucks.eventservice.security.AuthenticatedCaller.isPlatformStaff(auth)) {
            return true;
        }
        UUID caller = com.innbucks.eventservice.security.AuthenticatedCaller.organizerUuid(auth);
        return caller != null && caller.equals(event.getTenantUserUuid());
    }

    /**
     * How many dates each series on a public list page has on sale or coming
     * up (TIC-72), in one grouped query; cached with the page.
     */
    private Map<UUID, Long> seriesDateCounts(Set<UUID> seriesIds) {
        Map<UUID, Long> counts = new java.util.HashMap<>();
        List<Object[]> rows = eventRepository.countUpcomingPublicSeriesDates(seriesIds,
                LocalDateTime.now(ZoneOffset.UTC));
        for (Object[] row : rows) {
            counts.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        return counts;
    }

    public Page<EventResponseDTO> searchEvents(
            String q,
            int page,
            int size,
            String sortBy
    ) {
        String sort = sortField(sortBy);
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.ASC, sort));
        log.debug("Searching events q={} page={} size={} sortBy={}", q, page, size, sortBy);
        String keyword = q == null ? "" : q.trim();
        Page<EventSnapshot> events = publicEventCatalog.page(
                PublicEventCatalog.PageKey.search(keyword, page, size, sort),
                pageable,
                () -> eventRepository.searchByKeyword(keyword, LocalDateTime.now(ZoneOffset.UTC), pageable),
                this::seriesDateCounts);
        return stripInternalIds(enrichSnapshots(events));
    }

    public Page<EventResponseDTO> getEventsByCountry(
            String country,
            int page,
            int size
    ) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("startDateTime").ascending());
        log.debug("Fetching active upcoming events by country={} page={} size={}", country, page, size);

        Page<EventSnapshot> entities = publicEventCatalog.page(
                PublicEventCatalog.PageKey.byCountry(country, page, size),
                pageable,
                () -> eventRepository.findPublicByCountry(country, LocalDateTime.now(ZoneOffset.UTC), pageable),
                this::seriesDateCounts);

        Page<EventResponseDTO> dtos = enrichSnapshots(entities);
        int n = 1;
        for (EventResponseDTO dto : dtos.getContent()) {
            dto.setEventNo(n++);
        }
        return stripInternalIds(dtos);
    }

    // Returns the event mapped to its DTO with availableTickets recomputed as
    // (totalCapacity − active booking items). Falls back to the stored value
    // when booking-service is unreachable (the gateway returns an empty map).
    private EventResponseDTO toDtoWithAvailability(Event event, Map<UUID, Long> activeCounts) {
        EventResponseDTO dto = eventMapper.toDTO(event);
        applyLiveAvailability(dto, event.getEventId(), event.getTotalCapacity(), activeCounts);
        return dto;
    }

    private static void applyLiveAvailability(EventResponseDTO dto, UUID eventId, Integer totalCapacity,
                                              Map<UUID, Long> activeCounts) {
        Long active = activeCounts == null ? null : activeCounts.get(eventId);
        if (dto != null && active != null && totalCapacity != null) {
            int remaining = Math.max(0, totalCapacity - active.intValue());
            dto.setAvailableTickets(remaining);
        }
    }

    /**
     * The cached-page twin of {@link #enrichWithAvailability}: a fresh DTO per
     * snapshot, decorated with the LIVE active-booking count (never cached —
     * see CLAUDE.md "Caching") and the organizer details.
     */
    private Page<EventResponseDTO> enrichSnapshots(Page<EventSnapshot> page) {
        List<EventSnapshot> content = page.getContent();
        List<UUID> ids = content.stream()
                .filter(Objects::nonNull)
                .map(EventSnapshot::eventId)
                .filter(Objects::nonNull)
                .toList();
        Map<UUID, Long> activeCounts = ids.isEmpty()
                ? Collections.emptyMap()
                : bookingGateway.activeCountsByEventIds(ids);
        Map<UUID, Long> finalCounts = activeCounts == null ? Collections.emptyMap() : activeCounts;
        Map<UUID, OrganizerDTO> organizers = resolveOrganizersByUuid(content.stream()
                .filter(Objects::nonNull)
                .map(EventSnapshot::tenantUserUuid)
                .toList());
        Map<UUID, String> zwgPricing = new java.util.LinkedHashMap<>();
        for (EventSnapshot snapshot : content) {
            if (snapshot != null && snapshot.eventId() != null) {
                zwgPricing.put(snapshot.eventId(), snapshot.zwgPricing());
            }
        }
        Map<UUID, EventPriceFromDTO> prices = priceFrom(zwgPricing);
        Map<UUID, UUID> maps = seatingMaps(ids);
        return page.map(snapshot -> {
            EventResponseDTO dto = snapshot.toDto();
            applyLiveAvailability(dto, snapshot.eventId(), snapshot.totalCapacity(), finalCounts);
            if (snapshot.tenantUserUuid() != null) {
                dto.setOrganizer(organizers.get(snapshot.tenantUserUuid()));
            }
            if (snapshot.eventId() != null) {
                dto.setPriceFrom(prices.get(snapshot.eventId()));
                dto.setSeatingMap(maps.get(snapshot.eventId()));
            }
            return dto;
        });
    }

    /**
     * Each event's "from" price for a list page: one seat-service call for the
     * events not in this pod's category cache, worked out now, never cached.
     * Empty when seat-service could not be asked: the page still serves.
     */
    private Map<UUID, EventPriceFromDTO> priceFrom(Map<UUID, String> zwgPricingByEvent) {
        if (zwgPricingByEvent.isEmpty()) {
            return Collections.emptyMap();
        }
        // The ZiG figure (TIC-181) for the events that also sell in ZiG: own
        // prices, or the official rate read once for the page. Best-effort.
        Map<UUID, com.innbucks.eventservice.zwg.ZwgFromPrice> zwg = zwgFromPrices == null
                ? Collections.emptyMap() : zwgFromPrices.forEvents(zwgPricingByEvent);
        Map<UUID, EventPriceFromDTO> prices = seatCategoryGateway.fetchPriceFrom(
                new java.util.ArrayList<>(zwgPricingByEvent.keySet()), zwg);
        return prices == null ? Collections.emptyMap() : prices;
    }

    private static String zwgPricingOf(Event event) {
        return event == null || event.getZwgPricing() == null ? null : event.getZwgPricing().name();
    }

    private com.innbucks.eventservice.zwg.ZwgFromPrices zwgFromPrices;

    /** The ZiG "from" price (TIC-181); absent in hand-built tests, where no event shows one. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setZwgFromPrices(com.innbucks.eventservice.zwg.ZwgFromPrices zwgFromPrices) {
        this.zwgFromPrices = zwgFromPrices;
    }

    /**
     * The approved map each event of a page sells on, when its seating plan is
     * published (TIC-45): one booking-service call for the events not in this
     * pod's cache. Empty when booking-service could not be asked, or in a
     * hand-built test with no gateway: the page still serves.
     */
    private Map<UUID, UUID> seatingMaps(List<UUID> eventIds) {
        if (seatingPlans == null || eventIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<UUID, UUID> maps = seatingPlans.publishedMaps(eventIds);
        return maps == null ? Collections.emptyMap() : maps;
    }

    private Page<EventResponseDTO> enrichWithAvailability(Page<Event> page) {
        List<Event> content = page.getContent();
        List<UUID> ids = content.stream()
                .map(Event::getEventId)
                .filter(Objects::nonNull)
                .toList();
        Map<UUID, Long> activeCounts = ids.isEmpty()
                ? Collections.emptyMap()
                : bookingGateway.activeCountsByEventIds(ids);
        if (activeCounts == null) activeCounts = Collections.emptyMap();
        Map<UUID, Long> finalCounts = activeCounts;
        Map<UUID, OrganizerDTO> organizers = resolveOrganizers(content);
        Map<UUID, String> zwgPricing = new java.util.LinkedHashMap<>();
        for (Event e : content) {
            if (e.getEventId() != null) {
                zwgPricing.put(e.getEventId(), zwgPricingOf(e));
            }
        }
        Map<UUID, EventPriceFromDTO> prices = priceFrom(zwgPricing);
        Map<UUID, UUID> maps = seatingMaps(ids);
        return page.map(e -> {
            EventResponseDTO dto = toDtoWithAvailability(e, finalCounts);
            attachOrganizer(dto, e, organizers);
            if (e.getEventId() != null) {
                dto.setPriceFrom(prices.get(e.getEventId()));
                dto.setSeatingMap(maps.get(e.getEventId()));
            }
            return dto;
        });
    }

    // Batch-resolve organizer (tenant) business details from user-service for
    // the events on this page. Keyed on the stable {@code tenantUserUuid} —
    // events whose uuid hasn't been backfilled yet are simply skipped (their
    // response will have a null organizer until the runner catches up).
    // Returns an empty map if user-service is unreachable (the gateway's
    // circuit breaker falls back) so listings still serve — just without
    // organizer details.
    private Map<UUID, OrganizerDTO> resolveOrganizers(Collection<Event> events) {
        return resolveOrganizersByUuid(events.stream()
                .map(Event::getTenantUserUuid)
                .toList());
    }

    private Map<UUID, OrganizerDTO> resolveOrganizersByUuid(Collection<UUID> uuids) {
        List<UUID> tenantUserUuids = uuids.stream()
                .filter(Objects::nonNull)
                .toList();
        Map<UUID, OrganizerDTO> organizers = organizerGateway.organizersByUserUuids(tenantUserUuids);
        return organizers == null ? Collections.emptyMap() : organizers;
    }

    private void attachOrganizer(EventResponseDTO dto, Event event, Map<UUID, OrganizerDTO> organizers) {
        if (dto != null && organizers != null && event.getTenantUserUuid() != null) {
            dto.setOrganizer(organizers.get(event.getTenantUserUuid()));
        }
    }

    private Map<UUID, Long> fetchActiveCounts(UUID eventId) {
        if (eventId == null) {
            return java.util.Collections.emptyMap();
        }
        Map<UUID, Long> counts = bookingGateway.activeCountsByEventIds(List.of(eventId));
        return counts == null ? java.util.Collections.emptyMap() : counts;
    }

    public EventResponseDTO createEvent(UUID tenantUserUuid, CreateEventRequestDTO request) {
        return createEvent(tenantUserUuid, request, null);
    }

    @Transactional
    public EventResponseDTO createEvent(UUID tenantUserUuid,
                                        CreateEventRequestDTO request, MultipartFile eventBanner) {
        log.info("Creating event tenantUserUuid={} title={} venue={} startDateTime={} capacity={} hasBanner={}",
                tenantUserUuid, request.getTitle(), request.getVenue(), request.getStartDateTime(),
                request.getTotalCapacity(), eventBanner != null && !eventBanner.isEmpty());
        Inserted inserted = insertEvent(tenantUserUuid, request, eventBanner);
        Event saved = inserted.event();
        EventResponseDTO created = toDtoWithAvailability(saved, fetchActiveCounts(saved.getEventId()));
        if (created != null) {
            created.setTermsText(inserted.terms());
        }
        return created;
    }

    /**
     * A recurring series' template (V24, TIC-70), created exactly as
     * {@link #createEvent} creates an event (the same checks, the same row,
     * terms as version 1) but with no banner and nothing asked of another
     * service, so it can run inside the series' own transaction. The caller
     * marks it a template.
     */
    @Transactional
    public Event createSeriesTemplate(UUID tenantUserUuid, CreateEventRequestDTO request) {
        return insertEvent(tenantUserUuid, request, null).event();
    }

    /** A new event row and its terms text (null when none). */
    private record Inserted(Event event, String terms) {}

    private Inserted insertEvent(UUID tenantUserUuid,
                                 CreateEventRequestDTO request, MultipartFile eventBanner) {
        if (tenantUserUuid == null) {
            // Defence in depth — the controller resolves this from the JWT and
            // the JwtFilter rejects pre-V20 tokens that lack the claim, so we
            // should never see null here on a healthy auth path.
            log.warn("Event create rejected, missing organizerUuid on token");
            throw new BadRequestException("Your session is missing organizer information. Please sign in again.");
        }

        // An event is in the country of the cell that sells it (TIC-153), never
        // the organizer's profile: that is free text ("ZW", "zimbabwe ") and is
        // missing on accounts created as shop staff or in the Super app, which
        // used to make event create refuse them ("missing country information").
        String country = marketTimeZone.countryName();

        // Market-local -> UTC, once, before anything reads these. The organizer
        // types the time the event starts where it happens ("07:00" for a 7am
        // Harare fun run); the columns store UTC. Converting here means the
        // duplicate probe below compares like with like — probing with the raw
        // local value would miss an existing event stored in UTC.
        LocalDateTime startUtc = marketTimeZone.toUtc(request.getStartDateTime());
        LocalDateTime endUtc = marketTimeZone.toUtc(request.getEndDateTime());
        LocalDateTime salesStartUtc = request.getSalesStartDateTime() == null
                ? null : marketTimeZone.toUtc(request.getSalesStartDateTime());
        LocalDateTime salesEndUtc = request.getSalesEndDateTime() == null
                ? null : marketTimeZone.toUtc(request.getSalesEndDateTime());
        requireSalesWindow(salesStartUtc, salesEndUtc, endUtc);
        // Terms become version 1, written once the event row exists (FK).
        String terms = termsAndQuestions == null ? null : EventTermsAndQuestions.cleanTerms(request.getTermsText());

        if (eventRepository.existsByTenantUserUuidAndTitleAndVenueAndStartDateTimeAndDeletedFalse(
                tenantUserUuid, request.getTitle(), request.getVenue(), startUtc)) {
            log.warn("Event create rejected, duplicate tenantUserUuid={} title={} venue={} startUtc={}",
                    tenantUserUuid, request.getTitle(), request.getVenue(), startUtc);
            throw new ConflictException("An event with the same title, venue and date already exists");
        }

        Event event = Event.builder()
                .tenantUserUuid(tenantUserUuid)
                // OWASP A03: sanitize free text on the write path so stored data
                // is safe regardless of how any client renders it.
                .title(HtmlSanitizer.stripAll(request.getTitle()))
                .settlementCode(SettlementCodes.normalizeOrDerive(
                        request.getSettlementCode(), request.getTitle()))
                .description(HtmlSanitizer.sanitizeRichText(request.getDescription()))
                .venue(HtmlSanitizer.stripAll(request.getVenue()))
                .country(country)
                .category(request.getCategory())
                .location(toLocation(request.getLocation()))
                .startDateTime(startUtc)
                .endDateTime(endUtc)
                .salesStartAt(salesStartUtc)
                .salesEndAt(salesEndUtc)
                .termsVersion(terms == null ? null : 1)
                .totalCapacity(request.getTotalCapacity())
                .availableTickets(request.getTotalCapacity())
                .deleted(false)
                // Newly created events start inactive; the tenant flips active=true
                // via PUT /events/{id}/activate once they're ready to publish.
                .active(false)
                .build();

        ValidatedBanner banner = validatedBanner(eventBanner);
        if (banner != null) {
            event.setBannerContentType(banner.contentType());
        }

        Event saved = eventRepository.save(event);
        if (banner != null) {
            eventRepository.writeBannerImage(saved.getEventId(), banner.bytes());
        }
        if (terms != null) {
            termsAndQuestions.recordFirstVersion(saved.getEventId(), terms);
        }
        if (salesStartUtc != null || salesEndUtc != null) {
            recordSalesWindowChange(saved.getEventId(), EventSalesWindowChange.ChangeType.CREATED,
                    null, salesStartUtc, null, salesEndUtc);
        }
        log.info("Event created eventId={} tenantUserUuid={}",
                saved.getEventId(), saved.getTenantUserUuid());
        return new Inserted(saved, terms);
    }

    /**
     * Replace an existing event's banner image.
     *
     * <p>Exists because the banner was previously write-once: {@link #validatedBanner}
     * ran only on the create path, so an organizer who uploaded the wrong poster
     * had no route back short of deleting the event — which would take its
     * bookings and seat categories with it.
     *
     * <p>Deliberately its own endpoint rather than folding multipart into
     * {@code PUT /events/{id}}: that call is JSON today and every existing client
     * sends JSON, so widening it would be a breaking change. This is the write
     * twin of {@code GET /events/{id}/banner}.
     *
     * <p>Validation is {@link #validatedBanner}'s, unchanged — size cap, content-type
     * allow-list and the magic-byte sniff that stops a script payload wearing an
     * {@code image/*} header. A missing/empty file is refused here rather than
     * silently no-op'ing (the create path's behaviour), because on a
     * replace the caller plainly meant to change something; use
     * {@link #deleteEventBanner} to clear.
     */
    @Transactional
    public EventResponseDTO replaceEventBanner(UUID tenantUserUuid, String role, UUID eventId, MultipartFile banner) {
        log.info("Replacing event banner eventId={} tenantUserUuid={} role={}", eventId, tenantUserUuid, role);
        if (banner == null || banner.isEmpty()) {
            throw new BadRequestException(NO_BANNER);
        }
        Event event = requireOwnedEvent(tenantUserUuid, role, eventId, "update");
        ValidatedBanner validated = validatedBanner(banner);
        eventRepository.writeBannerImage(eventId, validated.bytes());
        event.setBannerContentType(validated.contentType());
        // The bytes are not a mapped field, so a replace with the same content
        // type would leave the entity clean: no flush, no @PreUpdate, and the
        // bannerUrl below would keep the previous ?v=. Stamp updatedAt here so
        // the entity is always dirty.
        event.setUpdatedAt(LocalDateTime.now(ZoneOffset.UTC));
        // saveAndFlush, NOT save: @PreUpdate runs at FLUSH, and inside this
        // @Transactional method the flush would otherwise happen at commit —
        // after the mapper has already read updatedAt. The DTO would then carry
        // the PREVIOUS ?v= on bannerUrl (or fall back to createdAt on an event
        // updated for the first time), so the one response that must hand the
        // client a fresh URL would hand it the cached one. Pinned by
        // replaceBanner_swapsTheStoredBytes_andVersionsTheBannerUrl.
        Event saved = eventRepository.saveAndFlush(event);
        publicEventCatalog.invalidateAll();
        log.info("Event banner replaced eventId={} tenantUserUuid={} contentType={} bytes={}",
                eventId, tenantUserUuid, saved.getBannerContentType(), banner.getSize());
        return toDtoWithAvailability(saved, fetchActiveCounts(saved.getEventId()));
    }

    /**
     * Clear an event's banner. Idempotent: an event with no banner returns
     * normally rather than 404-ing, so a double-tap in the dashboard is
     * harmless. The response's {@code bannerUrl} becomes null (the mapper keys
     * it off {@code bannerContentType}), which is the FE's signal to render the
     * placeholder.
     */
    @Transactional
    public EventResponseDTO deleteEventBanner(UUID tenantUserUuid, String role, UUID eventId) {
        log.info("Clearing event banner eventId={} tenantUserUuid={} role={}", eventId, tenantUserUuid, role);
        Event event = requireOwnedEvent(tenantUserUuid, role, eventId, "update");
        eventRepository.clearBannerImage(eventId);
        event.setBannerContentType(null);
        Event saved = eventRepository.save(event);
        publicEventCatalog.invalidateAll();
        log.info("Event banner cleared eventId={} tenantUserUuid={}", eventId, tenantUserUuid);
        return toDtoWithAvailability(saved, fetchActiveCounts(saved.getEventId()));
    }

    /**
     * Load a non-deleted event and enforce the same ownership rule the JSON
     * update path uses: SUPER_ADMIN passes, an EVENT_ORGANIZER must own the
     * event, and a pre-V6 row with no {@code tenantUserUuid} fails closed.
     */
    /**
     * Refuses a capacity that is already smaller than the seats allocated to the
     * event's seat categories.
     *
     * <p><b>The other half of the oversell guard.</b> seat-service refuses a
     * category that would push the allocation above the event's capacity, but
     * that leaves the same bad state reachable from this side: allocate 100 of
     * 100, then edit the event down to 80. The sellable ceiling is the sum of
     * category {@code totalSeats} — booking-service claims capacity per category
     * and never consults {@code totalCapacity} — so lowering capacity under the
     * allocation does not reduce what can be sold. It just makes the declared
     * number a lie, and the venue oversold by the difference.
     *
     * <p><b>Only the direction that can oversell is refused.</b> Raising capacity
     * is always fine, and a capacity that merely EXCEEDS the allocation is fine —
     * that is the normal state of a seat map still being built.
     *
     * <p><b>Fails CLOSED.</b> {@code fetchAllocatedSeats} returns an empty
     * Optional (not an empty list) when seat-service cannot be reached,
     * precisely so this cannot confuse "could not ask" with "nothing allocated"
     * and wave the cut through during an outage.
     *
     * <p><b>Legacy note:</b> an event already over-allocated before this guard
     * existed can only have its capacity edited UP to at least the allocation —
     * a partial correction that is still below it stays refused, because it is
     * still an oversold event. The other way out is deleting categories.
     */
    private void requireCapacityCoversAllocation(UUID eventId, int newCapacity) {
        long allocated = seatCategoryGateway.fetchAllocatedSeats(eventId)
                .orElseThrow(() -> {
                    log.warn("Capacity update refused, seat-service unreachable eventId={}", eventId);
                    return new ServiceUnavailableException(
                            "Cannot verify this event's allocated seats right now. "
                                    + "Please try again shortly.");
                });
        if (newCapacity < allocated) {
            log.warn("Capacity update refused, below allocation eventId={} requested={} allocated={}",
                    eventId, newCapacity, allocated);
            throw new ConflictException(
                    "This event's seat categories already allocate " + allocated
                            + " seats, so its capacity cannot be set to " + newCapacity
                            + ". Reduce or remove seat categories first.");
        }
    }

    /**
     * A seating plan (booking-service, TIC-36) sells no more places than the
     * event's capacity, so lowering the capacity below the plan is refused
     * (409). Asked only when the capacity goes down. FAILS CLOSED: no answer
     * from booking-service is a 503, never "no plan".
     */
    private void requireCapacityCoversSeatingPlan(UUID eventId, int newCapacity) {
        if (seatingPlans == null) {
            return;
        }
        int places = seatingPlans.placesIfKnown(eventId).orElseThrow(() -> {
            log.warn("Capacity update refused, booking-service unreachable for the seating plan eventId={}", eventId);
            return new ServiceUnavailableException("Cannot check this event's seating plan right now. "
                    + "Please try again shortly.");
        });
        if (newCapacity < places) {
            log.warn("Capacity update refused, below the seating plan eventId={} requested={} plan={}",
                    eventId, newCapacity, places);
            throw new ConflictException("This event's seating plan sells " + places
                    + " places, so its capacity cannot be set to " + newCapacity
                    + ". Sell fewer places in the plan first.");
        }
    }

    private com.innbucks.eventservice.client.SeatingPlanGateway seatingPlans;

    /** booking-service's seating plans (TIC-36); absent in hand-built tests, where no event has one. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSeatingPlans(com.innbucks.eventservice.client.SeatingPlanGateway seatingPlans) {
        this.seatingPlans = seatingPlans;
    }

    private Event requireOwnedEvent(UUID tenantUserUuid, String role, UUID eventId, String action) {
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> {
                    log.warn("{} failed, event not found eventId={} tenantUserUuid={}", action, eventId, tenantUserUuid);
                    return new NotFoundException("Event not found");
                });
        boolean isAdmin = "ROLE_SUPER_ADMIN".equals(role);
        if (!isAdmin && !java.util.Objects.equals(event.getTenantUserUuid(), tenantUserUuid)) {
            log.warn("Unauthorized {} attempt eventId={} tenantUserUuid={} ownerTenantUserUuid={}",
                    action, eventId, tenantUserUuid, event.getTenantUserUuid());
            throw new ForbiddenException("You are not authorized to update this event");
        }
        requireNotCancelled(event);
        return event;
    }

    @Transactional(readOnly = true)
    public BannerImage getEventBanner(UUID eventId) {
        return getEventBanner(eventId, null);
    }

    /**
     * The banner, or {@link BannerImage#notModified} when {@code ifNoneMatch}
     * already names it (TIC-186). Who may see it is read live every time; only
     * the bytes come from {@link com.innbucks.eventservice.cache.BannerCache}.
     */
    @Transactional(readOnly = true)
    public BannerImage getEventBanner(UUID eventId, String ifNoneMatch) {
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> new NotFoundException("Event not found"));
        // Same visibility rule as getEventById: a draft/rejected event's banner is
        // owner/admin-only; anonymous callers get 404 so the artwork of an
        // unpublished event isn't exposed by UUID.
        boolean published = publiclyVisible(event);
        if (!published && !callerMayViewUnpublished(event)) {
            throw new NotFoundException("Event not found");
        }
        if (event.getBannerContentType() == null) {
            throw new NotFoundException("No banner image has been uploaded for this event yet.");
        }
        long version = bannerVersion(event);
        String etag = com.innbucks.eventservice.cache.BannerCache.etag(eventId, version);
        if (com.innbucks.eventservice.cache.BannerCache.matches(ifNoneMatch, etag)) {
            return new BannerImage(null, event.getBannerContentType(), etag, true);
        }
        byte[] bytes = bannerCache == null
                ? eventRepository.findBannerImage(eventId).orElse(null)
                : bannerCache.get(eventId, version, () -> eventRepository.findBannerImage(eventId).orElse(null));
        if (bytes == null || bytes.length == 0) {
            throw new NotFoundException("No banner image has been uploaded for this event yet.");
        }
        return new BannerImage(bytes, event.getBannerContentType(), etag, false);
    }

    /** The {@code ?v=} of the event's {@code bannerUrl}: updatedAt, else createdAt, in milliseconds. */
    static long bannerVersion(Event event) {
        LocalDateTime stamp = event.getUpdatedAt() != null ? event.getUpdatedAt() : event.getCreatedAt();
        return stamp == null ? 0L : stamp.toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    private com.innbucks.eventservice.cache.BannerCache bannerCache;

    /** A setter so the plain-{@code new} unit tests keep their construction; with none, every read goes to Postgres. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setBannerCache(com.innbucks.eventservice.cache.BannerCache bannerCache) {
        this.bannerCache = bannerCache;
    }

    public record BannerImage(byte[] bytes, String contentType, String etag, boolean notModified) {
        public BannerImage(byte[] bytes, String contentType) {
            this(bytes, contentType, null, false);
        }
    }

    // OWASP A03: validate the user-supplied sort property against the allowlist
    // before handing it to Spring Data. A null/blank sortBy falls back to the
    // default sort field (matching the controllers' @RequestParam default); any
    // non-blank value outside the allowlist is a clean 400 rather than a 500
    // PropertyReferenceException (which also leaks entity field names).
    private static Sort ascendingSort(String sortBy) {
        return Sort.by(Sort.Direction.ASC, sortField(sortBy));
    }

    /** The validated sort property: the default for null/blank, a 400 for
     *  anything outside the allowlist. Runs BEFORE any cache lookup, so a
     *  bad sortBy is refused rather than becoming a cache key. */
    private static String sortField(String sortBy) {
        if (sortBy == null || sortBy.isBlank()) {
            return DEFAULT_SORT_FIELD;
        }
        if (!SORTABLE_FIELDS.contains(sortBy)) {
            throw new BadRequestException("Invalid sort field: " + sortBy);
        }
        return sortBy;
    }

    private static Location toLocation(LocationDTO dto) {
        if (dto == null) return null;
        return Location.builder()
                .latitude(dto.getLatitude())
                .longitude(dto.getLongitude())
                .build();
    }

    /** An upload that passed {@link #validatedBanner}: its bytes and its lower-cased content type. */
    record ValidatedBanner(byte[] bytes, String contentType) {}

    /**
     * A banner upload that must carry a file: refused when none was sent, then
     * checked like every banner. Shared with the series banner
     * ({@code SeriesEditService.replaceSeriesBanner}), so both say the same.
     */
    static ValidatedBanner requiredBanner(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException(NO_BANNER);
        }
        return validatedBanner(file);
    }

    /**
     * Validates an uploaded banner and returns it, or null when no file was sent
     * (the create path's "no banner"). The caller stores the bytes with
     * {@link EventRepository#writeBannerImage} and sets the content type on the
     * entity; nothing here touches the event.
     */
    private static ValidatedBanner validatedBanner(MultipartFile file) {
        if (file == null || file.isEmpty()) return null;
        if (file.getSize() > MAX_BANNER_BYTES) {
            throw new BadRequestException("That image is too large. Please use one under 10 MB.");
        }
        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_BANNER_CONTENT_TYPES.contains(contentType.toLowerCase())) {
            throw new BadRequestException("Please upload a JPG, PNG, or WEBP image.");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            // Genuine server-side I/O failure reading the upload stream — let
            // the catch-all in GlobalExceptionHandler return 500 with a
            // sanitised message. We wrap so the IOException doesn't escape
            // the @Transactional boundary unchecked.
            throw new RuntimeException("Failed to read banner image", e);
        }
        // OWASP A03: the declared Content-Type is attacker-controlled, so confirm
        // the payload really is one of the image formats we accept by matching its
        // magic-byte signature before we store (and later serve) it — this rejects
        // an HTML/script payload smuggled under an image/* header.
        if (!isSupportedImageSignature(bytes)) {
            throw new BadRequestException("Please upload a valid image file (JPG, PNG, or WEBP).");
        }
        return new ValidatedBanner(bytes, contentType.toLowerCase());
    }

    // Magic-byte sniff for the three banner formats we allow (GIF is rejected —
    // see ALLOWED_BANNER_CONTENT_TYPES). Signature-only (no full image decode) —
    // enough to reject non-image payloads without pulling in an image library.
    private static boolean isSupportedImageSignature(byte[] b) {
        if (b == null) {
            return false;
        }
        // JPEG: FF D8 FF
        if (b.length >= 3
                && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return true;
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (b.length >= 8
                && (b[0] & 0xFF) == 0x89 && (b[1] & 0xFF) == 0x50 && (b[2] & 0xFF) == 0x4E
                && (b[3] & 0xFF) == 0x47 && (b[4] & 0xFF) == 0x0D && (b[5] & 0xFF) == 0x0A
                && (b[6] & 0xFF) == 0x1A && (b[7] & 0xFF) == 0x0A) {
            return true;
        }
        // WEBP: bytes 0-3 "RIFF" (52 49 46 46) AND bytes 8-11 "WEBP" (57 45 42 50)
        if (b.length >= 12
                && (b[0] & 0xFF) == 0x52 && (b[1] & 0xFF) == 0x49 && (b[2] & 0xFF) == 0x46
                && (b[3] & 0xFF) == 0x46
                && (b[8] & 0xFF) == 0x57 && (b[9] & 0xFF) == 0x45 && (b[10] & 0xFF) == 0x42
                && (b[11] & 0xFF) == 0x50) {
            return true;
        }
        return false;
    }

    @Transactional
    public EventResponseDTO updateEvent(UUID tenantUserUuid, String role, UUID eventId, UpdateEventRequestDTO request) {
        log.info("Updating event eventId={} tenantUserUuid={} role={} req.title={} req.venue={} req.startDateTime={} req.endDateTime={} req.totalCapacity={}",
                eventId, tenantUserUuid, role,
                request.getTitle(), request.getVenue(), request.getStartDateTime(), request.getEndDateTime(), request.getTotalCapacity());
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> {
                    log.warn("Update failed, event not found eventId={} tenantUserUuid={}", eventId, tenantUserUuid);
                    return new NotFoundException("Event not found");
                });

        boolean isAdmin = "ROLE_SUPER_ADMIN".equals(role);

        // EVENT_ORGANIZER can update only own event. Pre-V6 rows without a
        // tenantUserUuid fail closed (admin must update via SUPER_ADMIN role
        // until backfill catches them up) — safer than silently allowing the
        // first organizer through.
        if (!isAdmin && !java.util.Objects.equals(event.getTenantUserUuid(), tenantUserUuid)) {
            log.warn("Unauthorized update attempt eventId={} tenantUserUuid={} ownerTenantUserUuid={}",
                    eventId, tenantUserUuid, event.getTenantUserUuid());
            throw new ForbiddenException("You are not authorized to update this event");
        }
        requireNotCancelled(event);
        // A series template's times are its next date's, set by the generator
        // (V24); every date's times and sales window come from the schedule.
        if (com.innbucks.eventservice.entity.SeriesState.isTemplate(event)
                && (request.getStartDateTime() != null || request.getEndDateTime() != null
                    || request.isSalesStartDateTimeSent() || request.isSalesEndDateTimeSent())) {
            throw new BadRequestException(SERIES_TEMPLATE_TIMES);
        }

        // Capture pre-patch values so we can tell whether a customer-affecting
        // field (start time / venue) actually changed. Only those trigger an
        // attendee notification — a description/category/capacity tweak does not.
        java.time.LocalDateTime oldStartDateTime = event.getStartDateTime();
        String oldVenue = event.getVenue();
        // And the sales window, for its change record (V22).
        LocalDateTime oldSalesStart = event.getSalesStartAt();
        LocalDateTime oldSalesEnd = event.getSalesEndAt();

        // OWASP A03: sanitize free text on the write path (title/venue plain-text,
        // description rich-text) before it lands on the entity. category is an
        // enum — no free text to sanitize.
        if (request.getTitle() != null)        event.setTitle(HtmlSanitizer.stripAll(request.getTitle()));
        // Pattern-validated at the DTO ([A-Za-z0-9]{3,12}); normalize to uppercase.
        if (request.getSettlementCode() != null)
            event.setSettlementCode(SettlementCodes.normalize(request.getSettlementCode()));
        if (request.getDescription() != null)  event.setDescription(HtmlSanitizer.sanitizeRichText(request.getDescription()));
        if (request.getVenue() != null)        event.setVenue(HtmlSanitizer.stripAll(request.getVenue()));
        if (request.getCategory() != null)     event.setCategory(request.getCategory());
        if (request.getLocation() != null)     event.setLocation(toLocation(request.getLocation()));
        // Same market-local -> UTC conversion as create. Converting BEFORE the
        // merged-order guard below matters on a single-sided update: comparing
        // an unconverted incoming value against the stored UTC one would be
        // comparing two different clocks, and would reject (or wave through)
        // the wrong edits by exactly the market's offset.
        if (request.getStartDateTime() != null)
            event.setStartDateTime(marketTimeZone.toUtc(request.getStartDateTime()));
        if (request.getEndDateTime() != null)
            event.setEndDateTime(marketTimeZone.toUtc(request.getEndDateTime()));
        // Guard the merged result: a single-sided update (only start or only
        // end) could still invert the order against the stored value, which
        // the request-level @AssertTrue can't catch.
        if (event.getStartDateTime() != null && event.getEndDateTime() != null
                && !event.getEndDateTime().isAfter(event.getStartDateTime())) {
            throw new BadRequestException("The event end time must be after the start time.");
        }
        // Explicit null clears either side; left out leaves it alone (see the
        // DTO's flags). Checked against the MERGED values, so moving the event's
        // end before a stored sales time, or one side past the other, is refused
        // too.
        // A date its series paused (V25, TIC-71) has its sales end at the pause.
        // Setting its sales window takes it out of the pause, starting from its
        // own end; any other edit is checked against its own end, not the
        // pause's, which can sit before a sales start still to come.
        if (event.getSeriesPausedAt() != null
                && (request.isSalesStartDateTimeSent() || request.isSalesEndDateTimeSent())) {
            event.setSalesEndAt(event.getSeriesPausedSalesEndAt());
            event.setSeriesPausedAt(null);
            event.setSeriesPausedSalesEndAt(null);
        }
        if (request.isSalesStartDateTimeSent()) {
            event.setSalesStartAt(request.getSalesStartDateTime() == null
                    ? null : marketTimeZone.toUtc(request.getSalesStartDateTime()));
        }
        if (request.isSalesEndDateTimeSent()) {
            event.setSalesEndAt(request.getSalesEndDateTime() == null
                    ? null : marketTimeZone.toUtc(request.getSalesEndDateTime()));
        }
        requireSalesWindow(event.getSalesStartAt(),
                event.getSeriesPausedAt() != null ? event.getSeriesPausedSalesEndAt() : event.getSalesEndAt(),
                event.getEndDateTime());
        if (request.isTermsTextSent() && termsAndQuestions != null) {
            termsAndQuestions.applyEdit(event, request.getTermsText());
        }
        if (request.getTotalCapacity() != null) {
            requireCapacityCoversAllocation(eventId, request.getTotalCapacity());
            if (request.getTotalCapacity() < event.getTotalCapacity()) {
                requireCapacityCoversSeatingPlan(eventId, request.getTotalCapacity());
            }
            int diff = request.getTotalCapacity() - event.getTotalCapacity();
            event.setTotalCapacity(request.getTotalCapacity());
            event.setAvailableTickets(event.getAvailableTickets() + diff);
        }

        Event saved = eventRepository.save(event);
        if (!Objects.equals(oldSalesStart, saved.getSalesStartAt())
                || !Objects.equals(oldSalesEnd, saved.getSalesEndAt())) {
            recordSalesWindowChange(saved.getEventId(), EventSalesWindowChange.ChangeType.CHANGED,
                    oldSalesStart, saved.getSalesStartAt(), oldSalesEnd, saved.getSalesEndAt());
        }
        publicEventCatalog.invalidateAll();
        log.info("Event updated eventId={} tenantUserUuid={} title={} venue={} startDateTime={} endDateTime={}",
                eventId, tenantUserUuid, saved.getTitle(), saved.getVenue(), saved.getStartDateTime(), saved.getEndDateTime());

        // Notify confirmed attendees only when the start time or venue moved —
        // best-effort, never blocks the update (the gateway swallows failures).
        boolean startChanged = request.getStartDateTime() != null
                && !java.util.Objects.equals(oldStartDateTime, saved.getStartDateTime());
        boolean venueChanged = request.getVenue() != null
                && !java.util.Objects.equals(oldVenue, saved.getVenue());
        if (startChanged || venueChanged) {
            bookingNotificationGateway.notifyEventChange(
                    saved.getEventId(),
                    BookingNotificationGateway.CHANGE_UPDATED,
                    saved.getTitle(),
                    // In words at the market's local time: this goes straight into
                    // the buyers' message (it used to be the raw UTC value).
                    startChanged ? NOTICE_TIME.format(marketTimeZone.toMarketLocal(saved.getStartDateTime())) : null,
                    venueChanged ? saved.getVenue() : null);
        }

        EventResponseDTO updated = toDtoWithAvailability(saved, fetchActiveCounts(saved.getEventId()));
        if (termsAndQuestions != null && updated != null) {
            updated.setTermsText(termsAndQuestions.currentText(saved));
        }
        return updated;
    }

    public EventResponseDTO updateEvent(UUID tenantUserUuid, UUID eventId, UpdateEventRequestDTO request) {
        return updateEvent(tenantUserUuid, "ROLE_EVENT_ORGANIZER", eventId, request);
    }

    // Internal: called by booking-service when a booking transitions to
    // CONFIRMED so the event's stored availableTickets matches reality.
    // Returns the new availableTickets value. Throws when the event is
    // missing or capacity would underflow.
    @Transactional
    public int consumeAvailability(UUID eventId, int count) {
        if (count <= 0) {
            throw new BadRequestException("count must be positive");
        }
        log.info("Consuming availability eventId={} count={}", eventId, count);
        int updated = eventRepository.decrementAvailableTickets(eventId, count);
        if (updated == 0) {
            // Either the event doesn't exist or available < count.
            Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                    .orElseThrow(() -> new NotFoundException("Event not found"));
            throw new ConflictException("Insufficient availability: requested=" + count
                    + " available=" + event.getAvailableTickets());
        }
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> new NotFoundException("Event not found"));
        log.info("Availability consumed eventId={} count={} remaining={}",
                eventId, count, event.getAvailableTickets());
        return event.getAvailableTickets();
    }

    // Internal: called by booking-service when a confirmed booking is
    // reversed (admin refund, no-show, real-payment failure compensation)
    // so the seats it consumed return to the available pool. Returns the
    // new availableTickets value. Clamped to totalCapacity at the SQL
    // level — a buggy or replayed release can't push available above the
    // event's seat count. Callers should guard against double-release with
    // a per-booking idempotency flag (see Booking.availability_released);
    // hitting an over-cap clamp throws here so the caller knows to inspect.
    @Transactional
    public int releaseAvailability(UUID eventId, int count) {
        if (count <= 0) {
            throw new BadRequestException("count must be positive");
        }
        log.info("Releasing availability eventId={} count={}", eventId, count);
        int updated = eventRepository.releaseAvailableTickets(eventId, count);
        if (updated == 0) {
            Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                    .orElseThrow(() -> new NotFoundException("Event not found"));
            throw new ConflictException("Cannot release " + count + " ticket(s): would exceed totalCapacity"
                    + " available=" + event.getAvailableTickets()
                    + " total=" + event.getTotalCapacity());
        }
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> new NotFoundException("Event not found"));
        log.info("Availability released eventId={} count={} remaining={}",
                eventId, count, event.getAvailableTickets());
        return event.getAvailableTickets();
    }

    /** The refusal when ticket sales would open at or after the event's end. */
    /** An edit of a series template that names times (V24). */
    public static final String SERIES_TEMPLATE_TIMES =
            "A series gets its dates and sales times from its schedule. Leave the times out.";

    public static final String SALES_START_AFTER_END_MESSAGE = "Ticket sales must open before the event ends.";
    /** The refusal when ticket sales would close at or before they open. */
    public static final String SALES_END_NOT_AFTER_START_MESSAGE = "Ticket sales must close after they open.";
    /** The refusal when ticket sales would close after the event's end. */
    public static final String SALES_END_AFTER_END_MESSAGE = "Ticket sales must close by the time the event ends.";

    /**
     * The sales window's shape, all values UTC, null = no schedule on that side:
     * sales open strictly before the event ends, close strictly after they open,
     * and close no later than the event ends. Sales closing AT the event's end is
     * allowed (it is the same as no sales end). {@link SalesStatus} relies on
     * the second rule: a sales end before the sales start would leave an event
     * that is both closed and not yet open.
     */
    private static void requireSalesWindow(LocalDateTime salesStartUtc, LocalDateTime salesEndUtc,
                                           LocalDateTime endUtc) {
        if (salesStartUtc != null && endUtc != null && !salesStartUtc.isBefore(endUtc)) {
            throw new BadRequestException(SALES_START_AFTER_END_MESSAGE);
        }
        if (salesEndUtc != null && salesStartUtc != null && !salesEndUtc.isAfter(salesStartUtc)) {
            throw new BadRequestException(SALES_END_NOT_AFTER_START_MESSAGE);
        }
        if (salesEndUtc != null && endUtc != null && salesEndUtc.isAfter(endUtc)) {
            throw new BadRequestException(SALES_END_AFTER_END_MESSAGE);
        }
    }

    /** Appends one sales-window change (V22), in the caller's transaction. A no-op when not wired. */
    private void recordSalesWindowChange(UUID eventId, EventSalesWindowChange.ChangeType type,
                                         LocalDateTime oldStart, LocalDateTime newStart,
                                         LocalDateTime oldEnd, LocalDateTime newEnd) {
        if (salesWindowChanges == null) {
            return;
        }
        salesWindowChanges.save(EventSalesWindowChange.builder()
                .eventId(eventId)
                .changeType(type)
                .oldSalesStartAt(oldStart)
                .newSalesStartAt(newStart)
                .oldSalesEndAt(oldEnd)
                .newSalesEndAt(newEnd)
                .build());
    }

    /**
     * Who set or moved the event's ticket sales window, and when (V22), newest
     * first, at most 200. The event's organizer or platform staff
     * ({@code isStaff}, the read set). A deleted event's record is not served:
     * the event itself is a 404 by then.
     */
    @Transactional(readOnly = true)
    public List<SalesWindowChangeDTO> salesWindowHistory(UUID tenantUserUuid, boolean isStaff, UUID eventId) {
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> new NotFoundException("Event not found"));
        if (!isStaff && (tenantUserUuid == null
                || !Objects.equals(event.getTenantUserUuid(), tenantUserUuid))) {
            // The same 404 as a missing event: no existence oracle for another
            // organizer's events.
            log.warn("Sales window history refused, not the owner eventId={} tenantUserUuid={}",
                    eventId, tenantUserUuid);
            throw new NotFoundException("Event not found");
        }
        if (salesWindowChanges == null) {
            throw new IllegalStateException("Sales window history is not wired");
        }
        return salesWindowChanges.findTop200ByEventIdOrderByChangedAtDesc(eventId).stream()
                .map(change -> SalesWindowChangeDTO.of(change, event.getTenantUserUuid(), isStaff))
                .toList();
    }

    /**
     * Whether this event can be sold right now, for booking-service, which
     * asks before every sale ({@code GET /events/internal/sales-window}).
     * Read live from the row on every call, never from a cache: it decides a
     * sale. An unknown or deleted event is an ANSWER ({@code NOT_FOUND}), not
     * an error, so booking-service's Feign fallback can only ever mean
     * "event-service could not be asked". A draft or rejected event is
     * {@code NOT_PUBLISHED}; booking-service answers both with the same 404.
     */
    @Transactional(readOnly = true)
    public SalesWindowDTO salesWindow(UUID eventId) {
        return eventRepository.findByEventIdAndDeletedFalse(eventId)
                .map(event -> SalesWindowDTO.builder()
                        .eventId(event.getEventId())
                        .status(SalesStatus.of(event.isActive(), event.isRejected(), event.isCancelled(), event.isSalesPaused(),
                                event.getSalesStartAt(),
                                event.getSalesEndAt(), event.getEndDateTime(),
                                LocalDateTime.now(ZoneOffset.UTC)).name())
                        .salesStartDateTime(event.getSalesStartAt())
                        .salesEndDateTime(event.getSalesEndAt())
                        .startDateTime(event.getStartDateTime())
                        .endDateTime(event.getEndDateTime())
                        .cancelledAt(event.getCancelledAt())
                        .postponedAt(event.getPostponedAt())
                        .refundWindowUntil(event.getRefundWindowUntil())
                        .title(event.getTitle())
                        .tenantUserUuid(event.getTenantUserUuid())
                        .termsVersion(event.getTermsVersion())
                        .maxTicketsPerPhone(event.getMaxTicketsPerPhone())
                        .zwgPricing(event.getZwgPricing() == null ? null : event.getZwgPricing().name())
                        .queueAdmitPerMinute(event.getQueueAdmitPerMinute())
                        .bookingQuestions(termsAndQuestions == null
                                ? List.of() : termsAndQuestions.questions(event.getEventId()))
                        .build())
                .orElseGet(() -> SalesWindowDTO.builder()
                        .eventId(eventId)
                        .status(SalesWindowDTO.NOT_FOUND)
                        .build());
    }

    /**
     * One version of the event's terms (V16): what a buyer of that version
     * accepted. Readable by whoever can read the event, so a draft's terms are
     * the same 404 as the draft.
     */
    @Transactional(readOnly = true)
    public com.innbucks.eventservice.dto.EventTermsDTO getTerms(UUID eventId, int version) {
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> new NotFoundException("Event not found"));
        boolean published = publiclyVisible(event);
        if (!published && !callerMayViewUnpublished(event)) {
            throw new NotFoundException("Event not found");
        }
        if (termsAndQuestions == null) {
            throw new NotFoundException("Terms not found");
        }
        return termsAndQuestions.terms(eventId, version);
    }

    /**
     * Replaces the event's booking questions (V16). The same people who may
     * edit the event may do this: its organizer, or a SUPER_ADMIN.
     */
    @Transactional
    public com.innbucks.eventservice.dto.BookingQuestionsResponseDTO replaceBookingQuestions(
            UUID tenantUserUuid, String role, UUID eventId,
            com.innbucks.eventservice.dto.BookingQuestionsRequestDTO request) {
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> new NotFoundException("Event not found"));
        boolean isAdmin = "ROLE_SUPER_ADMIN".equals(role);
        if (!isAdmin && !java.util.Objects.equals(event.getTenantUserUuid(), tenantUserUuid)) {
            log.warn("Booking questions refused, not the owner eventId={} tenantUserUuid={} owner={}",
                    eventId, tenantUserUuid, event.getTenantUserUuid());
            throw new ForbiddenException("You are not authorized to update this event");
        }
        if (termsAndQuestions == null) {
            throw new IllegalStateException("Booking questions are not wired");
        }
        return com.innbucks.eventservice.dto.BookingQuestionsResponseDTO.builder()
                .eventId(eventId)
                .questions(termsAndQuestions.replace(eventId, request))
                .build();
    }

    /**
     * Publish. With the review step off (V17), as before: the owner, a
     * SUPER_ADMIN or a PRODUCT_MANAGER puts the event live, and the first time
     * an organizer does, the review staff are told so they can look.
     *
     * <p>With the step on, the OWNER's publish of an event never approved
     * submits it for review instead: it stays unpublished, staff are told, and
     * a rejected event the owner publishes again is resubmitted. Staff
     * publishing an event awaiting review approves it and puts it live. An
     * event approved once is published by its owner freely (no re-review,
     * owner decision 2026-11-03).
     *
     * <p>The change commits before anything is sent or booking-service is
     * asked for counts, so no notice goes out for a publish that rolled back.
     */
    public EventResponseDTO activateEvent(UUID tenantUserUuid, String role, UUID eventId) {
        log.info("Activating event eventId={} tenantUserUuid={} role={}", eventId, tenantUserUuid, role);
        String actor = currentActorName();
        LifecycleChange change = inWritePhase(() -> {
            Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                    .orElseThrow(() -> {
                        log.warn("Activate failed, event not found eventId={} tenantUserUuid={}", eventId, tenantUserUuid);
                        return new NotFoundException("Event not found");
                    });

            // Publishing someone else's event is the PRODUCT_MANAGER's actual
            // remit: "approve an event" means make it live, and a manager owns
            // nothing, so the ownership check must let them through. Read from the
            // security context rather than the `role` string — getCurrentRole()
            // is findFirst() over the authorities, so for a caller holding several
            // roles it returns an arbitrary one. NOT PRODUCT_OFFICER: read-only,
            // and already refused at the door by @PreAuthorize.
            boolean isAdmin = "ROLE_SUPER_ADMIN".equals(role) || callerMayPublishAnyEvent();
            if (!isAdmin && !java.util.Objects.equals(event.getTenantUserUuid(), tenantUserUuid)) {
                log.warn("Unauthorized activate attempt eventId={} tenantUserUuid={} ownerTenantUserUuid={}",
                        eventId, tenantUserUuid, event.getTenantUserUuid());
                throw new ForbiddenException("You are not authorized to activate this event");
            }
            requireNotCancelled(event);
            boolean review = reviewRequired();
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

            // An admin-rejected event is never published by this call. With the
            // review step on, its OWNER resubmits it (after editing); staff use
            // PUT /events/{id}/approve. With the step off, as before, it waits for
            // an approve. Either way active=true => rejected=false holds.
            if (event.isRejected()) {
                if (review && !isAdmin) {
                    event.setRejected(false);
                    event.setRejectionReason(null);
                    event.setSubmittedAt(now);
                    Event saved = eventRepository.save(event);
                    publicEventCatalog.invalidateAll();
                    log.info("Event resubmitted for review eventId={} tenantUserUuid={}", eventId, tenantUserUuid);
                    return new LifecycleChange(saved, () -> announceSubmitted(saved));
                }
                log.warn("Activate refused, event is admin-rejected eventId={} tenantUserUuid={}", eventId, tenantUserUuid);
                throw new ConflictException("This event has been rejected by an administrator and cannot be activated");
            }

            ReviewStatus status = ReviewStatus.of(event);
            if (review && !isAdmin && status != ReviewStatus.APPROVED) {
                if (status == ReviewStatus.SUBMITTED) {
                    // Already waiting: nothing changes and nobody is told twice.
                    return new LifecycleChange(event, null);
                }
                event.setSubmittedAt(now);
                Event saved = eventRepository.save(event);
                publicEventCatalog.invalidateAll();
                log.info("Event submitted for review eventId={} tenantUserUuid={}", eventId, tenantUserUuid);
                return new LifecycleChange(saved, () -> announceSubmitted(saved));
            }
            if (review && isAdmin && status == ReviewStatus.DRAFT) {
                // Staff never publish a draft its organizer has not finished.
                throw new ConflictException(NOT_SUBMITTED_YET);
            }

            boolean wasActive = event.isActive();
            boolean firstApproval = event.getApprovedAt() == null;
            if (firstApproval) {
                event.setApprovedAt(now);
                // Who approved: staff publishing under review, or nobody (went
                // live without a review: the step is off, or staff published it
                // themselves while it was off).
                event.setApprovedBy(review && isAdmin ? actor : null);
            }
            goLive(event);
            Event saved = eventRepository.save(event);
            publicEventCatalog.invalidateAll();
            log.info("Event activated eventId={} tenantUserUuid={} firstApproval={}", eventId, tenantUserUuid,
                    firstApproval);
            // The organizer hears only on a real state change: a repeated
            // activate on a live event must not re-send. The staff hear the
            // first time an organizer puts an event live without a review.
            boolean approvedNow = review && isAdmin && firstApproval;
            boolean tellStaff = !review && !isAdmin && firstApproval;
            Runnable notices = () -> {
                if (!wasActive) {
                    if (approvedNow) {
                        organizerNotificationGateway.notifyEventApprovedAndLive(
                                saved.getTenantUserUuid(), saved.getEventId(), saved.getTitle(), salesOpenNote(saved));
                    } else {
                        organizerNotificationGateway.notifyEventActivated(
                                saved.getTenantUserUuid(), saved.getEventId(), saved.getTitle(), salesOpenNote(saved));
                    }
                }
                if (tellStaff) {
                    announcePublished(saved);
                }
            };
            return new LifecycleChange(saved, notices);
        });
        return finish(change);
    }

    @Transactional
    public EventResponseDTO deactivateEvent(UUID tenantUserUuid, String role, UUID eventId) {
        log.info("Deactivating event eventId={} tenantUserUuid={} role={}", eventId, tenantUserUuid, role);
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> {
                    log.warn("Deactivate failed, event not found eventId={} tenantUserUuid={}", eventId, tenantUserUuid);
                    return new NotFoundException("Event not found");
                });

        boolean isAdmin = "ROLE_SUPER_ADMIN".equals(role);
        if (!isAdmin && !java.util.Objects.equals(event.getTenantUserUuid(), tenantUserUuid)) {
            log.warn("Unauthorized deactivate attempt eventId={} tenantUserUuid={} ownerTenantUserUuid={}",
                    eventId, tenantUserUuid, event.getTenantUserUuid());
            throw new ForbiddenException("You are not authorized to deactivate this event");
        }
        requireNotCancelled(event);

        boolean wasActive = event.isActive();
        event.setActive(false);
        if (seriesTemplates != null) {
            seriesTemplates.unpublished(event);
        }
        Event saved = eventRepository.save(event);
        publicEventCatalog.invalidateAll();
        log.info("Event deactivated eventId={} tenantUserUuid={}", eventId, tenantUserUuid);
        // Tell the owning organizer their event was unpublished (email-first,
        // WhatsApp fallback via user-service). Only on a real state change —
        // deactivating an already-inactive event must not re-send. Best-effort.
        if (wasActive) {
            organizerNotificationGateway.notifyEventDeactivated(saved.getTenantUserUuid(), saved.getTitle());
        }
        return toDtoWithAvailability(saved, fetchActiveCounts(saved.getEventId()));
    }

    /** As {@link #rejectEvent(UUID, String)} with no reason (review step off only). */
    public EventResponseDTO rejectEvent(UUID eventId) {
        return rejectEvent(eventId, null);
    }

    /**
     * Admin moderation: flag an event as rejected so it is removed from every
     * public bookable listing. Also flips {@code active=false} so the event
     * drops into the inactive listing (where an admin can still find it) and so
     * the invariant {@code active=true => rejected=false} holds. SUPER_ADMIN /
     * PRODUCT_MANAGER-gated at the controller; acts on any tenant's event.
     *
     * <p>V17: the reason, staff's own words with markup stripped, is kept on
     * the event and sent to the organizer. With the review step on it is
     * required. A rejection clears the approval, so the event is reviewed again
     * before it goes live (step on) or the staff are told when it does (off).
     */
    public EventResponseDTO rejectEvent(UUID eventId, String reason) {
        String cleaned = cleanReason(reason);
        if (cleaned == null && reviewRequired()) {
            throw new BadRequestException(REJECTION_REASON_REQUIRED);
        }
        log.info("Rejecting event eventId={}", eventId);
        LifecycleChange change = inWritePhase(() -> {
            Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                    .orElseThrow(() -> {
                        log.warn("Reject failed, event not found eventId={}", eventId);
                        return new NotFoundException("Event not found");
                    });
            requireNotCancelled(event);
            boolean wasRejected = event.isRejected();
            event.setRejected(true);
            event.setActive(false);
            if (seriesTemplates != null) {
                seriesTemplates.unpublished(event);
            }
            event.setApprovedAt(null);
            event.setApprovedBy(null);
            event.setSubmittedAt(null);
            if (cleaned != null || !wasRejected) {
                event.setRejectionReason(cleaned);
            }
            Event saved = eventRepository.save(event);
            publicEventCatalog.invalidateAll();
            log.info("Event rejected eventId={} tenantUserUuid={}", eventId, saved.getTenantUserUuid());
            // Tell the owning organizer their event was declined (email-first,
            // WhatsApp fallback via user-service). Only on a real state change —
            // re-rejecting an already-rejected event must not re-send. Best-effort.
            return new LifecycleChange(saved, wasRejected ? null
                    : () -> organizerNotificationGateway.notifyEventRejected(
                            saved.getTenantUserUuid(), saved.getEventId(), saved.getTitle(), saved.getRejectionReason()));
        });
        return finish(change);
    }

    /**
     * Admin moderation: approve. With the review step off, as before: clear a
     * previous rejection and leave {@code active=false}, so the organizer
     * re-publishes when ready; approving an event never rejected is a no-op.
     *
     * <p>With the step on (V17), an event awaiting review or rejected is
     * approved AND published, and the organizer told it is live. A draft never
     * submitted is refused (409); an event already approved is a no-op, so an
     * event its organizer unpublished is not put back live behind their back.
     */
    public EventResponseDTO approveEvent(UUID eventId) {
        log.info("Approving event eventId={}", eventId);
        String actor = currentActorName();
        boolean review = reviewRequired();
        LifecycleChange change = inWritePhase(() -> {
            Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                    .orElseThrow(() -> {
                        log.warn("Approve failed, event not found eventId={}", eventId);
                        return new NotFoundException("Event not found");
                    });
            requireNotCancelled(event);
            ReviewStatus status = ReviewStatus.of(event);
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            if (review) {
                if (status == ReviewStatus.APPROVED) {
                    return new LifecycleChange(event, null);
                }
                if (status == ReviewStatus.DRAFT) {
                    throw new ConflictException(NOT_SUBMITTED_YET);
                }
                event.setRejected(false);
                event.setRejectionReason(null);
                event.setApprovedAt(now);
                event.setApprovedBy(actor);
                goLive(event);
                Event saved = eventRepository.save(event);
                publicEventCatalog.invalidateAll();
                log.info("Event approved and published eventId={} tenantUserUuid={}", eventId,
                        saved.getTenantUserUuid());
                return new LifecycleChange(saved, () -> organizerNotificationGateway.notifyEventApprovedAndLive(
                        saved.getTenantUserUuid(), saved.getEventId(), saved.getTitle(), salesOpenNote(saved)));
            }
            boolean wasRejected = event.isRejected();
            event.setRejected(false);
            if (wasRejected) {
                // Staff cleared it: when its organizer publishes it again the
                // staff are not told about an event they have just approved.
                event.setRejectionReason(null);
                event.setApprovedAt(now);
                event.setApprovedBy(actor);
            }
            Event saved = eventRepository.save(event);
            publicEventCatalog.invalidateAll();
            log.info("Event approved eventId={} tenantUserUuid={}", eventId, saved.getTenantUserUuid());
            // Tell the owning organizer their event has been approved (email-first,
            // WhatsApp fallback via user-service). Only on a real state change —
            // approving a never-rejected event is a documented no-op and must not
            // send. Best-effort — never fails approval.
            return new LifecycleChange(saved, wasRejected
                    ? () -> organizerNotificationGateway.notifyEventApproved(saved.getTenantUserUuid(), saved.getTitle())
                    : null);
        });
        return finish(change);
    }

    // ---- The review step's helpers (V17) ----

    static final String NOT_SUBMITTED_YET =
            "The organizer hasn't submitted this event for review yet.";
    static final String REJECTION_REASON_REQUIRED =
            "Please say why the event is not approved. The organizer sees your note.";
    static final int MAX_REJECTION_REASON = 1000;

    /** A write and what to send once it has committed (null: nothing). */
    private record LifecycleChange(Event event, Runnable notices) {}

    /**
     * Puts the event live. A series template (V24) never goes live itself: its
     * series starts making dates instead, and the template stays unpublished
     * (chk_events_series_unpublished refuses anything else).
     */
    private void goLive(Event event) {
        if (com.innbucks.eventservice.entity.SeriesState.isTemplate(event)) {
            if (seriesTemplates != null) {
                seriesTemplates.published(event);
            }
            return;
        }
        event.setActive(true);
    }

    private boolean reviewRequired() {
        return reviewPolicy != null && reviewPolicy.required();
    }

    private LifecycleChange inWritePhase(java.util.function.Supplier<LifecycleChange> write) {
        return transactionTemplate == null ? write.get() : transactionTemplate.execute(status -> write.get());
    }

    /** After the commit: the notices (best-effort, each gateway swallows its own failure), then the live counts. */
    private EventResponseDTO finish(LifecycleChange change) {
        if (change.notices() != null) {
            try {
                change.notices().run();
            } catch (RuntimeException ex) {
                log.warn("Event notices failed eventId={} cause={}", change.event().getEventId(), ex.toString());
            }
        }
        Event event = change.event();
        return toDtoWithAvailability(event, fetchActiveCounts(event.getEventId()));
    }

    private static String cleanReason(String reason) {
        if (reason == null) {
            return null;
        }
        // stripAll returns null only for null, handled above.
        String cleaned = HtmlSanitizer.stripAll(reason).replaceAll("[\\p{Cntrl}&&[^\\n]]", " ").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() <= MAX_REJECTION_REASON ? cleaned : cleaned.substring(0, MAX_REJECTION_REASON);
    }

    /** Who is acting, for {@code approved_by}: the token's name (an email for staff). */
    private static String currentActorName() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            return null;
        }
        String name = auth.getName().trim();
        return name.length() <= 254 ? name : name.substring(0, 254);
    }

    private static final java.time.format.DateTimeFormatter NOTICE_TIME =
            java.time.format.DateTimeFormatter.ofPattern("EEE d MMM yyyy 'at' HH:mm", java.util.Locale.ENGLISH);

    /** "Ticket sales open on Sat 14 Nov 2026 at 10:00." for sales that start later, else null. */
    private String salesOpenNote(Event event) {
        LocalDateTime opens = event.getSalesStartAt();
        if (opens == null || !opens.isAfter(LocalDateTime.now(ZoneOffset.UTC))) {
            return null;
        }
        return "Ticket sales open on " + NOTICE_TIME.format(marketTimeZone.toMarketLocal(opens)) + ".";
    }

    private void announceSubmitted(Event event) {
        organizerNotificationGateway.notifyEventSubmitted(event.getTenantUserUuid(), event.getEventId(), event.getTitle());
        if (staffNotificationGateway == null) {
            return;
        }
        String organizer = organizerName(event.getTenantUserUuid());
        staffNotificationGateway.notifyReviewStaff(
                com.innbucks.eventservice.client.StaffNotificationGateway.EVENT_SUBMITTED, event.getEventId(),
                clip("Event awaiting approval: " + safeNoticeTitle(event), 200),
                organizer + " submitted \"" + safeNoticeTitle(event) + "\" for review. "
                        + startsLine(event)
                        + "Approve it to put it live, or reject it with a reason the organizer will see.",
                event.getTenantUserUuid(), organizer);
    }

    private void announcePublished(Event event) {
        if (staffNotificationGateway == null) {
            return;
        }
        String organizer = organizerName(event.getTenantUserUuid());
        staffNotificationGateway.notifyReviewStaff(
                com.innbucks.eventservice.client.StaffNotificationGateway.EVENT_PUBLISHED, event.getEventId(),
                clip("New event published: " + safeNoticeTitle(event), 200),
                organizer + " published \"" + safeNoticeTitle(event) + "\". It is live on Ticketize now. "
                        + startsLine(event)
                        + "If it should not be on sale, reject it with a reason the organizer will see.",
                event.getTenantUserUuid(), organizer);
    }

    private String startsLine(Event event) {
        if (event.getStartDateTime() == null) {
            return "";
        }
        return "It starts " + NOTICE_TIME.format(marketTimeZone.toMarketLocal(event.getStartDateTime()))
                + (event.getVenue() == null || event.getVenue().isBlank() ? "" : " at " + event.getVenue().trim())
                + ". ";
    }

    /** The organizer's business name for a staff notice; best-effort, never fails one. */
    private String organizerName(UUID organizerUuid) {
        if (organizerUuid != null) {
            try {
                Map<UUID, OrganizerDTO> found = organizerGateway.organizersByUserUuids(List.of(organizerUuid));
                OrganizerDTO organizer = found == null ? null : found.get(organizerUuid);
                if (organizer != null && organizer.getBusinessName() != null
                        && !organizer.getBusinessName().isBlank()) {
                    return organizer.getBusinessName().trim();
                }
            } catch (RuntimeException ex) {
                log.debug("Organizer name unavailable for a staff notice organizerUuid={} cause={}",
                        organizerUuid, ex.toString());
            }
        }
        return "An organizer";
    }

    private static String safeNoticeTitle(Event event) {
        return event.getTitle() == null || event.getTitle().isBlank() ? "an event" : event.getTitle().trim();
    }

    private static String clip(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 3) + "...";
    }

    @Transactional
    public void deleteEvent(UUID tenantUserUuid, String role, UUID eventId) {
        log.info("Deleting event eventId={} tenantUserUuid={} role={}", eventId, tenantUserUuid, role);
        Event event = eventRepository.findByEventIdAndDeletedFalse(eventId)
                .orElseThrow(() -> {
                    log.warn("Delete failed, event not found eventId={} tenantUserUuid={}", eventId, tenantUserUuid);
                    return new NotFoundException("Event not found");
                });

        boolean isAdmin = "ROLE_SUPER_ADMIN".equals(role);

        // EVENT_ORGANIZER can delete only own event;
        if (!isAdmin && !java.util.Objects.equals(event.getTenantUserUuid(), tenantUserUuid)) {
            log.warn("Unauthorized delete attempt eventId={} tenantUserUuid={} ownerTenantUserUuid={}",
                    eventId, tenantUserUuid, event.getTenantUserUuid());
            throw new ForbiddenException("You are not authorized to delete this event");
        }
        if (event.isCancelled()) {
            // Its buyers are owed refunds and still open it from their tickets.
            throw new com.innbucks.eventservice.exception.ApiProblemException(
                    org.springframework.http.HttpStatus.CONFLICT, EventLifecycleService.EVENT_CANCELLED,
                    "A cancelled event stays on record for its buyers. It can't be deleted.");
        }
        boolean template = com.innbucks.eventservice.entity.SeriesState.isTemplate(event);
        if (!template) {
            requireNoBookings(eventId);
        }

        event.setDeleted(true);
        if (template && seriesTemplates != null) {
            // Deleting a series' template ends the series (V24). Its dates are
            // ordinary events and stay as they are.
            seriesTemplates.ended(event);
        }
        eventRepository.save(event);
        publicEventCatalog.invalidateAll();
        log.info("Event deleted (soft) eventId={} tenantUserUuid={} seriesTemplate={}", eventId, tenantUserUuid,
                template);
        // Nobody holds a ticket (requireNoBookings), so nobody is told: an event
        // with sold tickets is cancelled (POST /events/{id}/cancel), never deleted.
    }

    /** The refusal when a DELETE meets an event someone holds a ticket for (TIC-58). */
    public static final String HAS_BOOKINGS = "HAS_BOOKINGS";

    /**
     * Refuses to delete an event with an active booking (PENDING or CONFIRMED):
     * its buyers would be left with tickets to nothing and no refund on record.
     * Such an event is cancelled instead. Fails closed: when booking-service
     * cannot be asked, nothing is deleted (503).
     */
    private void requireNoBookings(UUID eventId) {
        Map<UUID, Long> counts = bookingGateway.activeCountsIfKnown(List.of(eventId))
                .orElseThrow(() -> new com.innbucks.eventservice.exception.ServiceUnavailableException(
                        "We couldn't check the event's bookings just now, so nothing was deleted. Try again."));
        long active = counts.getOrDefault(eventId, 0L);
        if (active > 0) {
            throw new com.innbucks.eventservice.exception.ApiProblemException(
                    org.springframework.http.HttpStatus.CONFLICT, HAS_BOOKINGS,
                    "People hold tickets for this event. Cancel it instead, so they are refunded.",
                    Map.of("activeBookings", active));
        }
    }

    /** Every write to a cancelled event is refused (TIC-58): it is final. */
    private static void requireNotCancelled(Event event) {
        if (event.isCancelled()) {
            throw new com.innbucks.eventservice.exception.ApiProblemException(
                    org.springframework.http.HttpStatus.CONFLICT, EventLifecycleService.EVENT_CANCELLED,
                    EventLifecycleService.CANCELLED_MESSAGE);
        }
    }

    /**
     * Who may read an event by id: anyone when it is published, or when it was
     * published and then cancelled (its buyers still open it from their
     * tickets); otherwise only its owner and platform staff.
     */
    private static boolean publiclyVisible(Event event) {
        return (event.isActive() && !event.isRejected())
                || (event.isCancelled() && event.getApprovedAt() != null);
    }

    public void deleteEvent(UUID tenantUserUuid, UUID eventId) {
        deleteEvent(tenantUserUuid, "ROLE_EVENT_ORGANIZER", eventId);
    }

}
