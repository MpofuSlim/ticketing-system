package com.innbucks.eventservice.service;

import com.innbucks.eventservice.dto.seating.CopyLayoutRequestDTO;
import com.innbucks.eventservice.dto.seating.CreateLayoutRequestDTO;
import com.innbucks.eventservice.dto.seating.LayoutCheckDTO;
import com.innbucks.eventservice.dto.seating.LayoutDTO;
import com.innbucks.eventservice.dto.seating.LayoutImageDTO;
import com.innbucks.eventservice.dto.seating.LayoutVersionDTO;
import com.innbucks.eventservice.dto.seating.LayoutVersionSummaryDTO;
import com.innbucks.eventservice.entity.SeatingLayout;
import com.innbucks.eventservice.entity.SeatingLayoutVersion;
import com.innbucks.eventservice.entity.Venue;
import com.innbucks.eventservice.exception.ApiProblemException;
import com.innbucks.eventservice.exception.FieldErrorsException;
import com.innbucks.eventservice.exception.ForbiddenException;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.repository.SeatingLayoutImageRepository;
import com.innbucks.eventservice.repository.SeatingLayoutRepository;
import com.innbucks.eventservice.repository.SeatingLayoutVersionRepository;
import com.innbucks.eventservice.repository.SeatingLayoutVersionRow;
import com.innbucks.eventservice.repository.VenueRepository;
import com.innbucks.eventservice.seating.LayoutContent;
import com.innbucks.eventservice.seating.LayoutContentCodec;
import com.innbucks.eventservice.seating.LayoutImages;
import com.innbucks.eventservice.seating.LayoutSummary;
import com.innbucks.eventservice.seating.LayoutValidator;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Seating layouts and their versions (TIC-33, TIC-35), on the V28 model.
 *
 * <ul>
 *   <li>A layout belongs to a venue the caller can see. An organizer's layout is
 *       its own (on its own venue or a shared one); a staff writer's is shared,
 *       on a shared venue.</li>
 *   <li>Only a DRAFT's map changes. A save carries the revision it loaded; a
 *       newer save in between is a 409. Every save is checked by
 *       {@link LayoutValidator} (every problem in one 400).</li>
 *   <li>At most one DRAFT or SUBMITTED version per layout. Changing an approved
 *       layout starts a new draft, from the newest version.</li>
 *   <li>Drafts are seen by their owner and staff only; an organizer sees a
 *       shared layout's approved versions only. Anything a caller may not see
 *       is the same 404 as a missing one.</li>
 *   <li>An approved version is public by its id ({@link #approved}) and never
 *       changes, so it can be cached for good.</li>
 * </ul>
 * A VEHICLE layout (TIC-74) is a seat grid ({@link LayoutContent.Vehicle}) and
 * belongs to no venue; a layout's map always matches its kind.
 * Submit and approve are {@link SeatingLayoutReviewService} (TIC-12).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SeatingLayoutService {

    static final String NOT_FOUND = "Layout not found";
    static final String VERSION_NOT_FOUND = "Layout version not found";
    static final int NAME_MAX = 120;

    private final SeatingLayoutRepository layouts;
    private final SeatingLayoutVersionRepository versions;
    private final VenueRepository venueRepository;
    private final VenueService venueService;
    private final SeatingLayoutImageRepository images;

    // ---------------------------------------------------------------- layouts

    @Transactional
    public LayoutDTO create(SeatingCaller caller, CreateLayoutRequestDTO request) {
        SeatingLayout.Kind kind = request.getKind() == null ? SeatingLayout.Kind.VENUE : request.getKind();
        LayoutContent content = LayoutContentCodec.parse(request.getContent(), "content");
        requireContentFits(kind, content);
        UUID owner = caller.ownerOfNew();
        Venue venue = null;
        if (kind == SeatingLayout.Kind.VEHICLE) {
            if (request.getVenueId() != null) {
                throw new FieldErrorsException(Map.of("venueId", "A vehicle layout belongs to no venue. Leave it out."));
            }
        } else {
            if (request.getVenueId() == null) {
                throw new FieldErrorsException(Map.of("venueId", "Pick the venue this layout belongs to."));
            }
            venue = venueFor(caller, request.getVenueId(), owner, "venueId");
        }
        SeatingLayout layout = layouts.save(SeatingLayout.builder()
                .layoutId(UUID.randomUUID())
                .kind(kind)
                .venueId(venue == null ? null : venue.getVenueId())
                .name(request.getName().trim())
                .ownerOrganizerUuid(owner)
                .build());
        newVersion(layout.getLayoutId(), 1, content, null);
        log.info("Seating layout created layoutId={} kind={} venueId={} shared={}", layout.getLayoutId(), kind,
                layout.getVenueId(), owner == null);
        return detail(caller, layout, venue);
    }

    @Transactional
    public LayoutDTO copy(SeatingCaller caller, CopyLayoutRequestDTO request) {
        SeatingLayoutVersion source = versions.findById(request.getFromVersionId())
                .orElseThrow(() -> new NotFoundException(VERSION_NOT_FOUND));
        SeatingLayout sourceLayout = layouts.findById(source.getLayoutId())
                .orElseThrow(() -> new NotFoundException(VERSION_NOT_FOUND));
        if (!maySeeVersion(caller, sourceLayout, source.getStatus())) {
            throw new NotFoundException(VERSION_NOT_FOUND);
        }
        UUID owner = caller.ownerOfNew();
        Venue venue = null;
        if (sourceLayout.getKind() == SeatingLayout.Kind.VEHICLE) {
            if (request.getVenueId() != null) {
                throw new FieldErrorsException(Map.of("venueId", "A vehicle layout belongs to no venue. Leave it out."));
            }
        } else {
            UUID venueId = request.getVenueId() != null ? request.getVenueId() : sourceLayout.getVenueId();
            venue = venueFor(caller, venueId, owner, "venueId");
        }
        String name = request.getName() != null && !request.getName().isBlank() ? request.getName().trim()
                : copyName(sourceLayout.getName());
        SeatingLayout layout = layouts.save(SeatingLayout.builder()
                .layoutId(UUID.randomUUID())
                .kind(sourceLayout.getKind())
                .venueId(venue == null ? null : venue.getVenueId())
                .name(name)
                .ownerOrganizerUuid(owner)
                .copiedFromVersionId(source.getVersionId())
                .build());
        newVersion(layout.getLayoutId(), 1, source.layout(), source);
        log.info("Seating layout copied layoutId={} fromVersionId={}", layout.getLayoutId(), source.getVersionId());
        return detail(caller, layout, venue);
    }

    @Transactional(readOnly = true)
    public Page<LayoutDTO> list(SeatingCaller caller, UUID venueId, SeatingLayout.Kind kind, int page, int size) {
        if (!caller.staffReader() && caller.organizerUuid() == null) {
            throw new ForbiddenException("Your session has no organizer account. Sign in again.");
        }
        Specification<SeatingLayout> spec = (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            where.add(cb.isNull(root.get("deletedAt")));
            if (venueId != null) {
                where.add(cb.equal(root.get("venueId"), venueId));
            }
            if (kind != null) {
                where.add(cb.equal(root.get("kind"), kind));
            }
            if (!caller.staffReader()) {
                where.add(cb.or(cb.isNull(root.get("ownerOrganizerUuid")),
                        cb.equal(root.get("ownerOrganizerUuid"), caller.organizerUuid())));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
        Page<SeatingLayout> found = layouts.findAll(spec,
                PageRequest.of(page, size, Sort.by("name").ascending().and(Sort.by("layoutId"))));
        List<SeatingLayout> rows = found.getContent();
        Map<UUID, List<SeatingLayoutVersionRow>> byLayout = versionRows(
                rows.stream().map(SeatingLayout::getLayoutId).toList());
        Map<UUID, String> venueNames = venueNames(rows.stream().map(SeatingLayout::getVenueId)
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        // A vehicle layout has no venue (TIC-74): never look a null id up (Map.of() refuses it).
        return found.map(layout -> toDto(caller, layout,
                layout.getVenueId() == null ? null : venueNames.get(layout.getVenueId()),
                byLayout.getOrDefault(layout.getLayoutId(), List.of()), false));
    }

    @Transactional(readOnly = true)
    public LayoutDTO get(SeatingCaller caller, UUID layoutId) {
        SeatingLayout layout = visible(caller, layoutId);
        return detail(caller, layout, null);
    }

    @Transactional
    public LayoutDTO rename(SeatingCaller caller, UUID layoutId, String name) {
        SeatingLayout layout = changeable(caller, layoutId);
        layout.setName(name.trim());
        layouts.save(layout);
        return detail(caller, layout, null);
    }

    /** Soft delete. Its versions stay: an approved one stays readable by id. */
    @Transactional
    public void delete(SeatingCaller caller, UUID layoutId) {
        SeatingLayout layout = changeable(caller, layoutId);
        layout.setDeletedAt(LocalDateTime.now(ZoneOffset.UTC));
        layouts.save(layout);
        log.info("Seating layout deleted layoutId={}", layoutId);
    }

    // --------------------------------------------------------------- versions

    /**
     * A new draft: from {@code content} when sent, else a copy of the newest
     * version. Refused while a draft or a submitted version is open.
     */
    @Transactional
    public LayoutDTO startDraft(SeatingCaller caller, UUID layoutId, Object content) {
        SeatingLayout.Kind kind = changeable(caller, layoutId).getKind();
        SeatingLayout layout = layouts.lockById(layoutId).orElseThrow(() -> new NotFoundException(NOT_FOUND));
        versions.findOpenVersion(layoutId).ifPresent(open -> {
            throw new ApiProblemException(HttpStatus.CONFLICT, "OPEN_VERSION_EXISTS",
                    open.getStatus() == SeatingLayoutVersion.Status.DRAFT
                            ? "This layout already has a draft (version " + open.getNumber() + "). Edit that one."
                            : "Version " + open.getNumber() + " is waiting for review. Wait for the decision "
                            + "before starting a new draft.",
                    Map.of("number", open.getNumber(), "status", open.getStatus().name()));
        });
        // The newest version: the map to start from when none is sent, and the
        // image (TIC-2) the new draft keeps either way.
        SeatingLayoutVersion newest = versions.findFirstByLayoutIdOrderByNumberDesc(layoutId).orElse(null);
        LayoutContent map;
        if (content != null) {
            map = LayoutContentCodec.parse(content, "content");
            requireContentFits(kind, map);
        } else if (newest != null) {
            map = newest.layout();
        } else {
            throw new FieldErrorsException(Map.of("content",
                    "This layout has no version to start from. Send the map."));
        }
        newVersion(layoutId, versions.nextNumber(layoutId), map, newest);
        return detail(caller, layout, null);
    }

    @Transactional(readOnly = true)
    public LayoutVersionDTO getVersion(SeatingCaller caller, UUID layoutId, int number) {
        SeatingLayout layout = visible(caller, layoutId);
        SeatingLayoutVersion version = versions.findByLayoutIdAndNumber(layoutId, number)
                .orElseThrow(() -> new NotFoundException(VERSION_NOT_FOUND));
        if (!maySeeVersion(caller, layout, version.getStatus())) {
            throw new NotFoundException(VERSION_NOT_FOUND);
        }
        return versionDto(version, true, caller.staffReader());
    }

    /** Saves a draft's map. The revision must be the one the caller loaded. */
    @Transactional
    public LayoutVersionDTO saveDraft(SeatingCaller caller, UUID layoutId, int number, long revision,
                                      Object content) {
        SeatingLayout.Kind kind = changeable(caller, layoutId).getKind();
        SeatingLayoutVersion version = versions.lockByLayoutIdAndNumber(layoutId, number)
                .orElseThrow(() -> new NotFoundException(VERSION_NOT_FOUND));
        requireDraft(version);
        Long stored = version.getRevision();
        long current = stored == null ? 0L : stored;
        if (current != revision) {
            throw new ApiProblemException(HttpStatus.CONFLICT, "LAYOUT_CHANGED",
                    "Someone else saved this draft after you opened it. Reload it and make your change again.",
                    Map.of("revision", current));
        }
        LayoutContent map = LayoutContentCodec.parse(content, "content");
        requireContentFits(kind, map);
        version.setContent(checked(map));
        SeatingLayoutVersion saved = versions.saveAndFlush(version);
        dropPhotosOfRemovedSections(saved);
        return versionDto(saved, true, caller.staffReader());
    }

    @Transactional
    public void deleteDraft(SeatingCaller caller, UUID layoutId, int number) {
        changeable(caller, layoutId);
        SeatingLayoutVersion version = versions.lockByLayoutIdAndNumber(layoutId, number)
                .orElseThrow(() -> new NotFoundException(VERSION_NOT_FOUND));
        requireDraft(version);
        // The draft's section photos (TIC-145) go with it (ON DELETE CASCADE);
        // their images, and the backdrop, may then be unused.
        List<String> unused = new java.util.ArrayList<>();
        images.findSectionPhotos(version.getVersionId()).forEach(p -> unused.add(p.getImageKey()));
        unused.add(version.getImageKey());
        versions.delete(version);
        // After the commit, best-effort: an image nothing names any more goes
        // (TIC-2). A failure leaves an unused image, nothing worse.
        removeImagesAfterCommit(unused);
    }

    /** Checks a map without saving it. */
    public LayoutCheckDTO check(Object content) {
        LayoutContent map = checked(LayoutContentCodec.parse(content, "content"));
        LayoutSummary summary = LayoutSummary.of(map);
        return LayoutCheckDTO.builder()
                .sectionCount(summary.sectionCount())
                .seatCount(summary.seatCount())
                .unitCount(summary.unitCount())
                .standingCapacity(summary.standingCapacity())
                .totalCapacity(summary.totalCapacity())
                .build();
    }

    /**
     * An approved version by its id, for anyone. Nothing in the answer can
     * change (no layout or venue name), which is what makes it cacheable for good.
     */
    @Transactional(readOnly = true)
    public LayoutVersionDTO approved(UUID versionId) {
        SeatingLayoutVersion version = versions.findById(versionId)
                .filter(v -> v.getStatus() == SeatingLayoutVersion.Status.APPROVED)
                .orElseThrow(() -> new NotFoundException(VERSION_NOT_FOUND));
        return versionDto(version, false, false);
    }

    // ---------------------------------------------------------------- helpers

    /**
     * The map checked, its problems keyed from the request body
     * ({@code content.sections[0].rows[1].seatTo}), the same shape the parser
     * answers in, so a client maps every problem to the editor one way.
     */
    static LayoutContent checked(LayoutContent map) {
        try {
            LayoutValidator.validate(map);
            return map;
        } catch (FieldErrorsException e) {
            Map<String, String> keyed = new LinkedHashMap<>();
            e.getErrors().forEach((key, message) ->
                    keyed.put("content".equals(key) || key.startsWith("content.") ? key : "content." + key, message));
            throw new FieldErrorsException(keyed);
        }
    }

    /**
     * A version's answer with its section photos (TIC-145). A photo whose
     * section the map no longer has is left out (a save removes those rows;
     * this covers the moment in between), and the key is the map's own spelling.
     */
    public LayoutVersionDTO versionDto(SeatingLayoutVersion v, boolean withWorkFields, boolean staff) {
        LayoutVersionDTO dto = toDto(v, withWorkFields, staff);
        List<SeatingLayoutImageRepository.SectionPhotoRow> rows = images.findSectionPhotos(v.getVersionId());
        if (rows.isEmpty()) {
            return dto;
        }
        Map<String, String> spelled = new java.util.HashMap<>();
        for (String code : sectionCodes(v.layout())) {
            spelled.put(code.toUpperCase(java.util.Locale.ROOT), code);
        }
        Map<String, LayoutImageDTO> photos = new java.util.TreeMap<>();
        for (SeatingLayoutImageRepository.SectionPhotoRow row : rows) {
            String code = spelled.get(row.getSectionCode().toUpperCase(java.util.Locale.ROOT));
            if (code != null) {
                photos.put(code, LayoutImages.view(row.getImageKey(), row.getWidth(), row.getHeight()));
            }
        }
        dto.setViewPhotos(photos.isEmpty() ? null : photos);
        return dto;
    }

    /** The codes of a map's sections; none for a vehicle. */
    static List<String> sectionCodes(LayoutContent map) {
        if (map == null || map.sections() == null) {
            return List.of();
        }
        return map.sections().stream().filter(java.util.Objects::nonNull)
                .map(LayoutContent.Section::code).filter(java.util.Objects::nonNull).toList();
    }

    /** After a map save: the photos of sections it no longer has go, and so may their images, after commit. */
    private void dropPhotosOfRemovedSections(SeatingLayoutVersion version) {
        List<String> codes = sectionCodes(version.layout()).stream()
                .map(c -> c.toUpperCase(java.util.Locale.ROOT)).distinct().toList();
        if (codes.isEmpty()) {
            return;
        }
        List<String> gone = images.findSectionPhotoKeysNotIn(version.getVersionId(), codes);
        if (gone.isEmpty()) {
            return;
        }
        images.deleteSectionPhotosNotIn(version.getVersionId(), codes);
        removeImagesAfterCommit(gone);
    }

    /** Best-effort, after the commit: images nothing names any more go (TIC-2). */
    private void removeImagesAfterCommit(java.util.Collection<String> keys) {
        java.util.Set<String> distinct = new java.util.LinkedHashSet<>(keys);
        distinct.remove(null);
        if (distinct.isEmpty()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (String key : distinct) {
                    try {
                        images.deleteIfUnused(key);
                    } catch (RuntimeException e) {
                        log.warn("Unused layout image not removed key={} error={}", key, e.toString());
                    }
                }
            }
        });
    }

    /** A new DRAFT holding {@code content}, with {@code imageFrom}'s image (TIC-2) when given. */
    private void newVersion(UUID layoutId, int number, LayoutContent content, SeatingLayoutVersion imageFrom) {
        SeatingLayoutVersion version = SeatingLayoutVersion.builder()
                .versionId(UUID.randomUUID())
                .layoutId(layoutId)
                .number(number)
                .status(SeatingLayoutVersion.Status.DRAFT)
                .imageKey(imageFrom == null ? null : imageFrom.getImageKey())
                .imageWidth(imageFrom == null ? null : imageFrom.getImageWidth())
                .imageHeight(imageFrom == null ? null : imageFrom.getImageHeight())
                .build();
        version.setContent(checked(content));
        versions.saveAndFlush(version);
        if (imageFrom != null) {
            images.copySectionPhotos(imageFrom.getVersionId(), version.getVersionId());
        }
    }

    private static void requireDraft(SeatingLayoutVersion version) {
        if (version.getStatus() != SeatingLayoutVersion.Status.DRAFT) {
            throw new ApiProblemException(HttpStatus.CONFLICT, "VERSION_NOT_DRAFT",
                    "Only a draft can be changed. Start a new draft to change this layout.",
                    Map.of("status", version.getStatus().name()));
        }
    }

    /** A vehicle layout holds a vehicle; a venue layout holds sections, never a vehicle (TIC-74). */
    static void requireContentFits(SeatingLayout.Kind kind, LayoutContent content) {
        if (kind == SeatingLayout.Kind.VEHICLE && content.vehicle() == null) {
            throw new FieldErrorsException(Map.of("content.vehicle",
                    "A vehicle layout needs its vehicle: its decks and their cells."));
        }
        if (kind != SeatingLayout.Kind.VEHICLE && content.vehicle() != null) {
            throw new FieldErrorsException(Map.of("content.vehicle",
                    "A venue layout has gates and sections, not a vehicle. Create a VEHICLE layout instead."));
        }
    }

    /**
     * The venue a new layout goes on: one the caller can see, not deleted. A
     * shared layout goes on a shared venue, so the catalogue never points into
     * an organizer's private one.
     */
    private Venue venueFor(SeatingCaller caller, UUID venueId, UUID owner, String field) {
        Venue venue;
        try {
            venue = venueService.visible(caller, venueId);
        } catch (NotFoundException e) {
            throw new FieldErrorsException(Map.of(field, "Venue not found."));
        }
        if (owner == null && venue.getOwnerOrganizerUuid() != null) {
            throw new FieldErrorsException(Map.of(field, "A shared layout goes on a shared venue."));
        }
        return venue;
    }

    /** A layout the caller can see, not deleted, else the 404 a missing one gets. */
    public SeatingLayout visible(SeatingCaller caller, UUID layoutId) {
        SeatingLayout layout = layouts.findById(layoutId).orElseThrow(() -> new NotFoundException(NOT_FOUND));
        if (layout.getDeletedAt() != null || !caller.maySee(layout.getOwnerOrganizerUuid())) {
            throw new NotFoundException(NOT_FOUND);
        }
        return layout;
    }

    /** A layout the caller can see and change: 404 when hidden, 403 when only visible. */
    public SeatingLayout changeable(SeatingCaller caller, UUID layoutId) {
        SeatingLayout layout = visible(caller, layoutId);
        if (!caller.mayChange(layout.getOwnerOrganizerUuid())) {
            throw new ForbiddenException("Only InnBucks can change a shared layout. Copy it to make your own.");
        }
        return layout;
    }

    private static boolean maySeeVersion(SeatingCaller caller, SeatingLayout layout,
                                         SeatingLayoutVersion.Status status) {
        if (caller.maySeeUnapproved(layout.getOwnerOrganizerUuid())) {
            return true;
        }
        return status == SeatingLayoutVersion.Status.APPROVED && caller.maySee(layout.getOwnerOrganizerUuid());
    }

    private static String copyName(String name) {
        String suffix = " (copy)";
        String base = name.length() + suffix.length() > NAME_MAX ? name.substring(0, NAME_MAX - suffix.length())
                : name;
        return base + suffix;
    }

    private LayoutDTO detail(SeatingCaller caller, SeatingLayout layout, Venue venue) {
        String venueName = venue != null ? venue.getName()
                : layout.getVenueId() == null ? null
                : venueRepository.findById(layout.getVenueId()).map(Venue::getName).orElse(null);
        return toDto(caller, layout, venueName,
                versionRows(List.of(layout.getLayoutId())).getOrDefault(layout.getLayoutId(), List.of()), true);
    }

    private Map<UUID, List<SeatingLayoutVersionRow>> versionRows(Collection<UUID> layoutIds) {
        if (layoutIds.isEmpty()) {
            return Map.of();
        }
        return versions.findRowsByLayoutIds(layoutIds).stream()
                .collect(Collectors.groupingBy(SeatingLayoutVersionRow::layoutId, LinkedHashMap::new,
                        Collectors.toList()));
    }

    private Map<UUID, String> venueNames(Set<UUID> venueIds) {
        if (venueIds.isEmpty()) {
            return Map.of();
        }
        return venueRepository.findAllById(venueIds).stream()
                .collect(Collectors.toMap(Venue::getVenueId, Venue::getName));
    }

    private static LayoutDTO toDto(SeatingCaller caller, SeatingLayout layout, String venueName,
                                   List<SeatingLayoutVersionRow> rows, boolean withVersions) {
        boolean unapproved = caller.maySeeUnapproved(layout.getOwnerOrganizerUuid());
        List<SeatingLayoutVersionRow> seen = rows.stream()
                .filter(r -> unapproved || r.status() == SeatingLayoutVersion.Status.APPROVED)
                .toList();
        Function<SeatingLayoutVersionRow, LayoutVersionSummaryDTO> summary = r -> summary(r, caller.staffReader());
        return LayoutDTO.builder()
                .layoutId(layout.getLayoutId())
                .kind(layout.getKind())
                .venueId(layout.getVenueId())
                .venueName(venueName)
                .name(layout.getName())
                .shared(layout.getOwnerOrganizerUuid() == null)
                .ownerOrganizerUuid(caller.staffReader() ? layout.getOwnerOrganizerUuid() : null)
                .editable(caller.mayChange(layout.getOwnerOrganizerUuid()))
                .copiedFromVersionId(layout.getCopiedFromVersionId())
                .latestApproved(seen.stream().filter(r -> r.status() == SeatingLayoutVersion.Status.APPROVED)
                        .findFirst().map(summary).orElse(null))
                .openVersion(seen.stream().filter(r -> r.status() == SeatingLayoutVersion.Status.DRAFT
                                || r.status() == SeatingLayoutVersion.Status.SUBMITTED)
                        .findFirst().map(summary).orElse(null))
                .versions(withVersions ? seen.stream().map(summary).toList() : null)
                .createdAt(layout.getCreatedAt())
                .updatedAt(layout.getUpdatedAt())
                .build();
    }

    private static LayoutVersionSummaryDTO summary(SeatingLayoutVersionRow r, boolean staff) {
        return LayoutVersionSummaryDTO.builder()
                .versionId(r.versionId())
                .number(r.number())
                .status(r.status())
                .revision(r.revision())
                .sectionCount(r.sectionCount())
                .seatCount(r.seatCount())
                .unitCount(r.unitCount())
                .standingCapacity(r.standingCapacity())
                .totalCapacity(r.totalCapacity())
                .submittedAt(r.submittedAt())
                .submittedBy(staff ? r.submittedBy() : null)
                .decidedAt(r.decidedAt())
                .decidedBy(decidedBy(r.decidedAt(), r.decidedBy(), staff))
                .rejectionReason(r.rejectionReason())
                .createdAt(r.createdAt())
                .updatedAt(r.updatedAt())
                .image(LayoutImages.view(r.imageKey(), r.imageWidth(), r.imageHeight()))
                .build();
    }

    /**
     * Who decided, as a caller may see it: staff see the staff member, everyone
     * else "InnBucks" (an organizer never learns which staff account decided,
     * as for event review and price history).
     */
    static String decidedBy(java.time.LocalDateTime decidedAt, String decidedBy, boolean staff) {
        if (decidedAt == null) {
            return null;
        }
        return staff && decidedBy != null ? decidedBy : "InnBucks";
    }

    /**
     * {@code withWorkFields}: revision and review fields, for owners and staff;
     * off on the public read. {@code staff}: who submitted and decided, by name.
     */
    static LayoutVersionDTO toDto(SeatingLayoutVersion v, boolean withWorkFields, boolean staff) {
        return LayoutVersionDTO.builder()
                .layoutId(v.getLayoutId())
                .versionId(v.getVersionId())
                .number(v.getNumber())
                .status(v.getStatus())
                .revision(withWorkFields ? v.getRevision() : null)
                .schemaVersion(v.getSchemaVersion())
                .sectionCount(v.getSectionCount())
                .seatCount(v.getSeatCount())
                .unitCount(v.getUnitCount())
                .standingCapacity(v.getStandingCapacity())
                .totalCapacity(v.getTotalCapacity())
                .submittedAt(withWorkFields ? v.getSubmittedAt() : null)
                .submittedBy(withWorkFields && staff ? v.getSubmittedBy() : null)
                .decidedAt(v.getDecidedAt())
                .decidedBy(withWorkFields ? decidedBy(v.getDecidedAt(), v.getDecidedBy(), staff) : null)
                .rejectionReason(withWorkFields ? v.getRejectionReason() : null)
                .createdAt(withWorkFields ? v.getCreatedAt() : null)
                .updatedAt(withWorkFields ? v.getUpdatedAt() : null)
                .image(LayoutImages.view(v.getImageKey(), v.getImageWidth(), v.getImageHeight()))
                .content(v.layout())
                .build();
    }
}
