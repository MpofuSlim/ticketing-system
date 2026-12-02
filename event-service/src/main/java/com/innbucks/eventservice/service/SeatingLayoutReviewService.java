package com.innbucks.eventservice.service;

import com.innbucks.eventservice.client.OrganizerGateway;
import com.innbucks.eventservice.client.OrganizerNotificationGateway;
import com.innbucks.eventservice.client.StaffNotificationGateway;
import com.innbucks.eventservice.dto.seating.LayoutVersionDTO;
import com.innbucks.eventservice.dto.seating.ReviewQueueItemDTO;
import com.innbucks.eventservice.entity.SeatingLayout;
import com.innbucks.eventservice.entity.SeatingLayoutVersion;
import com.innbucks.eventservice.entity.Venue;
import com.innbucks.eventservice.exception.ApiProblemException;
import com.innbucks.eventservice.exception.FieldErrorsException;
import com.innbucks.eventservice.exception.ForbiddenException;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.repository.SeatingLayoutVersionRepository;
import com.innbucks.eventservice.repository.SeatingReviewRow;
import com.innbucks.eventservice.repository.VenueRepository;
import com.innbucks.eventservice.util.HtmlSanitizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Review of seating layout versions (TIC-12).
 *
 * <ul>
 *   <li><b>Submit</b>: the owner (or InnBucks, for a shared layout) sends a
 *       DRAFT for review, at the revision it last saw. The map is checked again.
 *       It is then SUBMITTED: no edits, no new draft.</li>
 *   <li><b>Withdraw</b>: the owner takes a SUBMITTED version back to a DRAFT.</li>
 *   <li><b>Approve / reject</b>: SUPER_ADMIN or PRODUCT_MANAGER decide a
 *       SUBMITTED version; a rejection needs a reason. Both are final: the
 *       database never lets an APPROVED or REJECTED version change (V28, V29).
 *       To try again, the owner starts a new draft.</li>
 *   <li><b>Queue</b>: the versions waiting, oldest first, for staff.</li>
 * </ul>
 * Each change locks the version row first, so two reviewers deciding at once,
 * or a decision racing a withdraw, queue and the second sees the first.
 *
 * <p>The record of who submitted and who decided is on the version row
 * ({@code submitted_by}, {@code decided_by}): event-service has no audit log,
 * and the trigger keeps a decided version's row from ever changing.
 *
 * <p>Notices go after the commit, best-effort: staff hear about a submission,
 * the organizer about the decision. A change that rolls back tells nobody.
 */
@Service
@Slf4j
public class SeatingLayoutReviewService {

    /** Longest rejection reason kept (the column is 1000). */
    static final int REASON_MAX = 1000;

    private final SeatingLayoutService layoutService;
    private final SeatingLayoutVersionRepository versions;
    private final VenueRepository venueRepository;
    private final TransactionTemplate writeTx;

    private StaffNotificationGateway staffNotifications;
    private OrganizerNotificationGateway organizerNotifications;
    private OrganizerGateway organizerGateway;
    private Clock clock = Clock.systemUTC();

    public SeatingLayoutReviewService(SeatingLayoutService layoutService, SeatingLayoutVersionRepository versions,
                                      VenueRepository venueRepository,
                                      PlatformTransactionManager transactionManager) {
        this.layoutService = layoutService;
        this.versions = versions;
        this.venueRepository = venueRepository;
        this.writeTx = transactionManager == null ? null : new TransactionTemplate(transactionManager);
    }

    @Autowired(required = false)
    public void setStaffNotifications(StaffNotificationGateway staffNotifications) {
        this.staffNotifications = staffNotifications;
    }

    @Autowired(required = false)
    public void setOrganizerNotifications(OrganizerNotificationGateway organizerNotifications) {
        this.organizerNotifications = organizerNotifications;
    }

    @Autowired(required = false)
    public void setOrganizerGateway(OrganizerGateway organizerGateway) {
        this.organizerGateway = organizerGateway;
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    private record Change(SeatingLayout layout, SeatingLayoutVersion version) {}

    // ------------------------------------------------------------------ submit

    public LayoutVersionDTO submit(SeatingCaller caller, UUID layoutId, int number, long revision) {
        Change change = inWritePhase(() -> {
            SeatingLayout layout = layoutService.changeable(caller, layoutId);
            SeatingLayoutVersion version = locked(layoutId, number);
            if (version.getStatus() != SeatingLayoutVersion.Status.DRAFT) {
                throw new ApiProblemException(HttpStatus.CONFLICT, "VERSION_NOT_DRAFT",
                        "Only a draft can be sent for review.", Map.of("status", version.getStatus().name()));
            }
            requireRevision(version, revision);
            // Checked again: what goes for review must be a valid map today, and fit the layout's kind.
            SeatingLayoutService.requireContentFits(layout.getKind(), version.layout());
            SeatingLayoutService.checked(version.layout());
            version.setStatus(SeatingLayoutVersion.Status.SUBMITTED);
            version.setSubmittedAt(now());
            version.setSubmittedBy(caller.actor());
            version.setDecidedAt(null);
            version.setDecidedBy(null);
            version.setRejectionReason(null);
            return new Change(layout, versions.saveAndFlush(version));
        });
        log.info("Seating layout submitted layoutId={} number={}", layoutId, number);
        tellStaff(change);
        return SeatingLayoutService.toDto(change.version(), true, caller.staffReader());
    }

    // ---------------------------------------------------------------- withdraw

    public LayoutVersionDTO withdraw(SeatingCaller caller, UUID layoutId, int number) {
        Change change = inWritePhase(() -> {
            SeatingLayout layout = layoutService.changeable(caller, layoutId);
            SeatingLayoutVersion version = locked(layoutId, number);
            requireSubmitted(version, "Only a version waiting for review can be withdrawn.");
            version.setStatus(SeatingLayoutVersion.Status.DRAFT);
            version.setSubmittedAt(null);
            version.setSubmittedBy(null);
            return new Change(layout, versions.saveAndFlush(version));
        });
        log.info("Seating layout withdrawn layoutId={} number={}", layoutId, number);
        return SeatingLayoutService.toDto(change.version(), true, caller.staffReader());
    }

    // ---------------------------------------------------------------- decision

    public LayoutVersionDTO approve(SeatingCaller caller, UUID layoutId, int number) {
        requireReviewer(caller);
        Change change = inWritePhase(() -> {
            SeatingLayout layout = layoutService.visible(caller, layoutId);
            SeatingLayoutVersion version = locked(layoutId, number);
            requireSubmitted(version, "Only a version waiting for review can be approved.");
            version.setStatus(SeatingLayoutVersion.Status.APPROVED);
            version.setDecidedAt(now());
            version.setDecidedBy(caller.actor());
            return new Change(layout, versions.saveAndFlush(version));
        });
        log.info("Seating layout approved layoutId={} number={} by={}", layoutId, number, caller.actor());
        if (organizerNotifications != null) {
            organizerNotifications.notifyLayoutApproved(change.layout().getOwnerOrganizerUuid(), layoutId, number,
                    change.layout().getName());
        }
        return SeatingLayoutService.toDto(change.version(), true, caller.staffReader());
    }

    public LayoutVersionDTO reject(SeatingCaller caller, UUID layoutId, int number, String reason) {
        requireReviewer(caller);
        String cleaned = cleanReason(reason);
        if (cleaned == null) {
            throw new FieldErrorsException(Map.of("reason", "Say why it is rejected."));
        }
        Change change = inWritePhase(() -> {
            SeatingLayout layout = layoutService.visible(caller, layoutId);
            SeatingLayoutVersion version = locked(layoutId, number);
            requireSubmitted(version, "Only a version waiting for review can be rejected.");
            version.setStatus(SeatingLayoutVersion.Status.REJECTED);
            version.setDecidedAt(now());
            version.setDecidedBy(caller.actor());
            version.setRejectionReason(cleaned);
            return new Change(layout, versions.saveAndFlush(version));
        });
        log.info("Seating layout rejected layoutId={} number={} by={}", layoutId, number, caller.actor());
        if (organizerNotifications != null) {
            organizerNotifications.notifyLayoutRejected(change.layout().getOwnerOrganizerUuid(), layoutId, number,
                    change.layout().getName(), cleaned);
        }
        return SeatingLayoutService.toDto(change.version(), true, caller.staffReader());
    }

    // ------------------------------------------------------------------- queue

    public Page<ReviewQueueItemDTO> queue(SeatingCaller caller, int page, int size) {
        if (!caller.staffReader()) {
            throw new ForbiddenException("Only InnBucks staff can see the review queue.");
        }
        Page<SeatingReviewRow> rows = versions.findReviewQueue(PageRequest.of(page, size));
        List<SeatingReviewRow> content = rows.getContent();
        Map<UUID, String> venueNames = venueNames(content.stream().map(SeatingReviewRow::venueId)
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        Map<UUID, String> organizerNames = organizerNames(content.stream()
                .map(SeatingReviewRow::ownerOrganizerUuid).filter(Objects::nonNull).collect(Collectors.toSet()));
        return rows.map(r -> ReviewQueueItemDTO.builder()
                .layoutId(r.layoutId())
                .layoutName(r.layoutName())
                .kind(r.kind())
                .venueId(r.venueId())
                .venueName(r.venueId() == null ? null : venueNames.get(r.venueId()))
                .shared(r.ownerOrganizerUuid() == null)
                .ownerOrganizerUuid(r.ownerOrganizerUuid())
                .organizerName(r.ownerOrganizerUuid() == null ? null : organizerNames.get(r.ownerOrganizerUuid()))
                .versionId(r.versionId())
                .number(r.number())
                .sectionCount(r.sectionCount())
                .seatCount(r.seatCount())
                .unitCount(r.unitCount())
                .standingCapacity(r.standingCapacity())
                .totalCapacity(r.totalCapacity())
                .submittedAt(r.submittedAt())
                .submittedBy(r.submittedBy())
                .build());
    }

    // ----------------------------------------------------------------- helpers

    private static void requireReviewer(SeatingCaller caller) {
        if (!caller.staffWriter()) {
            throw new ForbiddenException("Only InnBucks can approve or reject a layout.");
        }
    }

    private SeatingLayoutVersion locked(UUID layoutId, int number) {
        return versions.lockByLayoutIdAndNumber(layoutId, number)
                .orElseThrow(() -> new NotFoundException(SeatingLayoutService.VERSION_NOT_FOUND));
    }

    private static void requireSubmitted(SeatingLayoutVersion version, String message) {
        if (version.getStatus() != SeatingLayoutVersion.Status.SUBMITTED) {
            throw new ApiProblemException(HttpStatus.CONFLICT, "VERSION_NOT_SUBMITTED", message,
                    Map.of("status", version.getStatus().name()));
        }
    }

    private static void requireRevision(SeatingLayoutVersion version, long revision) {
        Long stored = version.getRevision();
        long current = stored == null ? 0L : stored;
        if (current != revision) {
            throw new ApiProblemException(HttpStatus.CONFLICT, "LAYOUT_CHANGED",
                    "Someone else saved this draft after you opened it. Reload it and check it before sending "
                            + "it for review.",
                    Map.of("revision", current));
        }
    }

    /** Staff's words, without markup or control characters, at most {@link #REASON_MAX}; null when nothing is left. */
    static String cleanReason(String reason) {
        if (reason == null) {
            return null;
        }
        String cleaned = HtmlSanitizer.stripAll(reason).replaceAll("[\\p{Cntrl}&&[^\\n]]", " ").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() <= REASON_MAX ? cleaned : cleaned.substring(0, REASON_MAX);
    }

    private void tellStaff(Change change) {
        if (staffNotifications == null) {
            return;
        }
        SeatingLayout layout = change.layout();
        SeatingLayoutVersion version = change.version();
        UUID owner = layout.getOwnerOrganizerUuid();
        String who = owner == null ? "InnBucks" : organizerNames(List.of(owner)).getOrDefault(owner, "An organizer");
        String venue = layout.getVenueId() == null ? null
                : venueRepository.findById(layout.getVenueId()).map(Venue::getName).orElse(null);
        String message = who + " sent version " + version.getNumber() + " of the seating layout \""
                + layout.getName() + "\"" + (venue == null ? "" : " at " + venue) + " for review ("
                + version.getTotalCapacity() + " places).";
        staffNotifications.notifyLayoutSubmitted(layout.getLayoutId(), version.getNumber(),
                "Seating layout to review", message, owner, owner == null ? null : who);
    }

    private Map<UUID, String> venueNames(Collection<UUID> venueIds) {
        if (venueIds.isEmpty()) {
            return Map.of();
        }
        return venueRepository.findAllById(venueIds).stream()
                .collect(Collectors.toMap(Venue::getVenueId, Venue::getName));
    }

    /** Business names, best-effort: display only, never a decision. */
    private Map<UUID, String> organizerNames(Collection<UUID> organizerUuids) {
        if (organizerGateway == null || organizerUuids.isEmpty()) {
            return Map.of();
        }
        try {
            return organizerGateway.organizersByUserUuids(organizerUuids).entrySet().stream()
                    .filter(e -> e.getValue() != null && e.getValue().getBusinessName() != null)
                    .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().getBusinessName()));
        } catch (RuntimeException e) {
            log.warn("Organizer names unavailable for the layout review cause={}", e.toString());
            return Map.of();
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(java.time.ZoneOffset.UTC));
    }

    private <T> T inWritePhase(Supplier<T> work) {
        return writeTx == null ? work.get() : writeTx.execute(status -> work.get());
    }
}
