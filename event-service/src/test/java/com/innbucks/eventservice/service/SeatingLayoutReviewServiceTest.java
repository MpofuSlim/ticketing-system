package com.innbucks.eventservice.service;

import com.innbucks.eventservice.client.OrganizerGateway;
import com.innbucks.eventservice.client.OrganizerNotificationGateway;
import com.innbucks.eventservice.client.StaffNotificationGateway;
import com.innbucks.eventservice.dto.OrganizerDTO;
import com.innbucks.eventservice.dto.seating.LayoutVersionDTO;
import com.innbucks.eventservice.dto.seating.ReviewQueueItemDTO;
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
import com.innbucks.eventservice.repository.SeatingReviewRow;
import com.innbucks.eventservice.repository.VenueRepository;
import com.innbucks.eventservice.seating.LayoutFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Layout review (TIC-12) without a database. The database side is SeatingLayoutApiPostgresIT. */
class SeatingLayoutReviewServiceTest {

    private static final UUID ORGANIZER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-01T07:00:00Z");

    private final SeatingCaller organizer = new SeatingCaller(ORGANIZER, false, false, "events@arts.example");
    private final SeatingCaller otherOrganizer = new SeatingCaller(UUID.randomUUID(), false, false, "x@y.example");
    private final SeatingCaller reviewer = new SeatingCaller(null, true, true, "reviewer@innbucks.co.zw");
    private final SeatingCaller officer = new SeatingCaller(null, true, false, "officer@innbucks.co.zw");

    private SeatingLayoutRepository layouts;
    private SeatingLayoutVersionRepository versions;
    private VenueRepository venues;
    private StaffNotificationGateway staffNotifications;
    private OrganizerNotificationGateway organizerNotifications;
    private OrganizerGateway organizerGateway;
    private SeatingLayoutReviewService service;

    @BeforeEach
    void setUp() {
        layouts = mock(SeatingLayoutRepository.class);
        versions = mock(SeatingLayoutVersionRepository.class);
        venues = mock(VenueRepository.class);
        staffNotifications = mock(StaffNotificationGateway.class);
        organizerNotifications = mock(OrganizerNotificationGateway.class);
        organizerGateway = mock(OrganizerGateway.class);
        SeatingLayoutService layoutService = new SeatingLayoutService(layouts, versions, venues,
                new VenueService(venues, layouts), mock(SeatingLayoutImageRepository.class));
        service = new SeatingLayoutReviewService(layoutService, versions, venues, null);
        service.setStaffNotifications(staffNotifications);
        service.setOrganizerNotifications(organizerNotifications);
        service.setOrganizerGateway(organizerGateway);
        service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        when(versions.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        OrganizerDTO arts = new OrganizerDTO();
        arts.setBusinessName("Harare Arts Festival");
        when(organizerGateway.organizersByUserUuids(any())).thenReturn(Map.of(ORGANIZER, arts));
    }

    private SeatingLayout layout(UUID owner) {
        Venue venue = Venue.builder().venueId(UUID.randomUUID()).name("National Sports Stadium").build();
        when(venues.findById(venue.getVenueId())).thenReturn(Optional.of(venue));
        SeatingLayout layout = SeatingLayout.builder().layoutId(UUID.randomUUID()).kind(SeatingLayout.Kind.VENUE)
                .venueId(venue.getVenueId()).name("Football").ownerOrganizerUuid(owner).build();
        when(layouts.findById(layout.getLayoutId())).thenReturn(Optional.of(layout));
        return layout;
    }

    private SeatingLayoutVersion version(SeatingLayout layout, SeatingLayoutVersion.Status status, long revision) {
        SeatingLayoutVersion version = SeatingLayoutVersion.builder().versionId(UUID.randomUUID())
                .layoutId(layout.getLayoutId()).number(1).status(status).revision(revision).build();
        version.setContent(LayoutFixtures.stadium());
        when(versions.lockByLayoutIdAndNumber(layout.getLayoutId(), 1)).thenReturn(Optional.of(version));
        return version;
    }

    private static int status(Throwable e) {
        return ((ApiProblemException) e).getStatus().value();
    }

    // ------------------------------------------------------------------ submit

    @Test
    void submit_sendsTheDraft_recordsWho_andTellsStaff() {
        SeatingLayout layout = layout(ORGANIZER);
        SeatingLayoutVersion version = version(layout, SeatingLayoutVersion.Status.DRAFT, 2);

        LayoutVersionDTO dto = service.submit(organizer, layout.getLayoutId(), 1, 2);

        assertThat(version.getStatus()).isEqualTo(SeatingLayoutVersion.Status.SUBMITTED);
        assertThat(version.getSubmittedAt()).isEqualTo(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        assertThat(version.getSubmittedBy()).isEqualTo("events@arts.example");
        assertThat(dto.getStatus()).isEqualTo(SeatingLayoutVersion.Status.SUBMITTED);
        // An organizer is never shown who submitted (staff only).
        assertThat(dto.getSubmittedBy()).isNull();
        verify(staffNotifications).notifyLayoutSubmitted(eq(layout.getLayoutId()), eq(1),
                eq("Seating layout to review"),
                eq("Harare Arts Festival sent version 1 of the seating layout \"Football\" at National Sports "
                        + "Stadium for review (" + version.getTotalCapacity() + " places)."),
                eq(ORGANIZER), eq("Harare Arts Festival"));
    }

    @Test
    void submit_atAStaleRevision_isRefused_andNothingIsSent() {
        SeatingLayout layout = layout(ORGANIZER);
        SeatingLayoutVersion version = version(layout, SeatingLayoutVersion.Status.DRAFT, 4);

        assertThatThrownBy(() -> service.submit(organizer, layout.getLayoutId(), 1, 3))
                .isInstanceOf(ApiProblemException.class)
                .satisfies(e -> assertThat(status(e)).isEqualTo(409))
                .satisfies(e -> assertThat(((ApiProblemException) e).getErrorCode()).isEqualTo("LAYOUT_CHANGED"));
        assertThat(version.getStatus()).isEqualTo(SeatingLayoutVersion.Status.DRAFT);
        verifyNoInteractions(staffNotifications);
    }

    @Test
    void submit_onlyADraft() {
        SeatingLayout layout = layout(ORGANIZER);
        version(layout, SeatingLayoutVersion.Status.SUBMITTED, 1);

        assertThatThrownBy(() -> service.submit(organizer, layout.getLayoutId(), 1, 1))
                .isInstanceOf(ApiProblemException.class)
                .hasMessage("Only a draft can be sent for review.")
                .satisfies(e -> assertThat(((ApiProblemException) e).getErrorCode()).isEqualTo("VERSION_NOT_DRAFT"));
    }

    @Test
    void submit_someoneElsesLayout_is404_andASharedOne_403() {
        SeatingLayout theirs = layout(UUID.randomUUID());
        assertThatThrownBy(() -> service.submit(organizer, theirs.getLayoutId(), 1, 0))
                .isInstanceOf(NotFoundException.class);

        SeatingLayout shared = layout(null);
        assertThatThrownBy(() -> service.submit(organizer, shared.getLayoutId(), 1, 0))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void submit_aSharedLayout_byStaff_namesInnBucks() {
        SeatingLayout shared = layout(null);
        version(shared, SeatingLayoutVersion.Status.DRAFT, 0);

        LayoutVersionDTO dto = service.submit(reviewer, shared.getLayoutId(), 1, 0);

        assertThat(dto.getSubmittedBy()).isEqualTo("reviewer@innbucks.co.zw");
        verify(staffNotifications).notifyLayoutSubmitted(eq(shared.getLayoutId()), eq(1), anyString(),
                contains("InnBucks sent version 1"), eq(null), eq(null));
    }

    // ---------------------------------------------------------------- withdraw

    @Test
    void withdraw_takesItBackToADraft() {
        SeatingLayout layout = layout(ORGANIZER);
        SeatingLayoutVersion version = version(layout, SeatingLayoutVersion.Status.SUBMITTED, 3);
        version.setSubmittedAt(LocalDateTime.now(ZoneOffset.UTC));
        version.setSubmittedBy("events@arts.example");

        service.withdraw(organizer, layout.getLayoutId(), 1);

        assertThat(version.getStatus()).isEqualTo(SeatingLayoutVersion.Status.DRAFT);
        assertThat(version.getSubmittedAt()).isNull();
        assertThat(version.getSubmittedBy()).isNull();
    }

    @Test
    void withdraw_onlyWhileWaiting() {
        SeatingLayout layout = layout(ORGANIZER);
        version(layout, SeatingLayoutVersion.Status.APPROVED, 3);

        assertThatThrownBy(() -> service.withdraw(organizer, layout.getLayoutId(), 1))
                .isInstanceOf(ApiProblemException.class)
                .hasMessage("Only a version waiting for review can be withdrawn.")
                .satisfies(e -> assertThat(((ApiProblemException) e).getErrorCode())
                        .isEqualTo("VERSION_NOT_SUBMITTED"));
    }

    // ---------------------------------------------------------------- decision

    @Test
    void approve_recordsWho_andTellsTheOrganizer() {
        SeatingLayout layout = layout(ORGANIZER);
        SeatingLayoutVersion version = version(layout, SeatingLayoutVersion.Status.SUBMITTED, 3);

        LayoutVersionDTO dto = service.approve(reviewer, layout.getLayoutId(), 1);

        assertThat(version.getStatus()).isEqualTo(SeatingLayoutVersion.Status.APPROVED);
        assertThat(version.getDecidedBy()).isEqualTo("reviewer@innbucks.co.zw");
        assertThat(version.getDecidedAt()).isEqualTo(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        assertThat(dto.getDecidedBy()).isEqualTo("reviewer@innbucks.co.zw");
        verify(organizerNotifications).notifyLayoutApproved(ORGANIZER, layout.getLayoutId(), 1, "Football");
    }

    @Test
    void approve_onlyByAReviewer() {
        SeatingLayout layout = layout(ORGANIZER);
        SeatingLayoutVersion version = version(layout, SeatingLayoutVersion.Status.SUBMITTED, 3);

        assertThatThrownBy(() -> service.approve(organizer, layout.getLayoutId(), 1))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.approve(officer, layout.getLayoutId(), 1))
                .isInstanceOf(ForbiddenException.class);
        assertThat(version.getStatus()).isEqualTo(SeatingLayoutVersion.Status.SUBMITTED);
    }

    @Test
    void approve_onlyWhileWaiting_andTellsNobodyOtherwise() {
        SeatingLayout layout = layout(ORGANIZER);
        version(layout, SeatingLayoutVersion.Status.DRAFT, 3);

        assertThatThrownBy(() -> service.approve(reviewer, layout.getLayoutId(), 1))
                .isInstanceOf(ApiProblemException.class)
                .hasMessage("Only a version waiting for review can be approved.")
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT.value()));
        verify(organizerNotifications, never()).notifyLayoutApproved(any(), any(), anyInt(), any());
    }

    @Test
    void reject_needsAReason_keepsItCleaned_andTellsTheOrganizer() {
        SeatingLayout layout = layout(ORGANIZER);
        SeatingLayoutVersion version = version(layout, SeatingLayoutVersion.Status.SUBMITTED, 3);

        assertThatThrownBy(() -> service.reject(reviewer, layout.getLayoutId(), 1, "  <b></b> "))
                .isInstanceOf(FieldErrorsException.class);
        assertThat(version.getStatus()).isEqualTo(SeatingLayoutVersion.Status.SUBMITTED);

        service.reject(reviewer, layout.getLayoutId(), 1, "<b>Gate 3</b> is missing.");

        assertThat(version.getStatus()).isEqualTo(SeatingLayoutVersion.Status.REJECTED);
        assertThat(version.getRejectionReason()).isEqualTo("Gate 3 is missing.");
        assertThat(version.getDecidedBy()).isEqualTo("reviewer@innbucks.co.zw");
        verify(organizerNotifications).notifyLayoutRejected(ORGANIZER, layout.getLayoutId(), 1, "Football",
                "Gate 3 is missing.");
    }

    @Test
    void anOrganizer_seesInnBucks_neverTheStaffMember() {
        SeatingLayoutVersion version = SeatingLayoutVersion.builder().versionId(UUID.randomUUID())
                .layoutId(UUID.randomUUID()).number(1).status(SeatingLayoutVersion.Status.APPROVED)
                .submittedBy("events@arts.example").decidedBy("reviewer@innbucks.co.zw")
                .decidedAt(LocalDateTime.now(ZoneOffset.UTC)).build();
        version.setContent(LayoutFixtures.stadium());

        LayoutVersionDTO forOrganizer = SeatingLayoutService.toDto(version, true, false);
        LayoutVersionDTO forStaff = SeatingLayoutService.toDto(version, true, true);
        LayoutVersionDTO forAnyone = SeatingLayoutService.toDto(version, false, false);

        assertThat(forOrganizer.getDecidedBy()).isEqualTo("InnBucks");
        assertThat(forOrganizer.getSubmittedBy()).isNull();
        assertThat(forStaff.getDecidedBy()).isEqualTo("reviewer@innbucks.co.zw");
        assertThat(forStaff.getSubmittedBy()).isEqualTo("events@arts.example");
        assertThat(forAnyone.getDecidedBy()).isNull();
        assertThat(forAnyone.getSubmittedBy()).isNull();
    }

    // ------------------------------------------------------------------- queue

    @Test
    void queue_isStaffOnly_withNames() {
        assertThatThrownBy(() -> service.queue(organizer, 0, 20)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.queue(otherOrganizer, 0, 20)).isInstanceOf(ForbiddenException.class);

        Venue venue = Venue.builder().venueId(UUID.randomUUID()).name("National Sports Stadium").build();
        when(venues.findAllById(any())).thenReturn(List.of(venue));
        SeatingReviewRow row = new SeatingReviewRow(UUID.randomUUID(), UUID.randomUUID(), 2, 2, 40, 0, 500, 540,
                LocalDateTime.now(ZoneOffset.UTC), "events@arts.example", "Football", SeatingLayout.Kind.VENUE,
                venue.getVenueId(), ORGANIZER);
        Page<SeatingReviewRow> page = new PageImpl<>(List.of(row));
        when(versions.findReviewQueue(any())).thenReturn(page);

        Page<ReviewQueueItemDTO> result = service.queue(officer, 0, 20);

        assertThat(result.getContent()).singleElement().satisfies(item -> {
            assertThat(item.getVenueName()).isEqualTo("National Sports Stadium");
            assertThat(item.getOrganizerName()).isEqualTo("Harare Arts Festival");
            assertThat(item.getShared()).isFalse();
            assertThat(item.getNumber()).isEqualTo(2);
            assertThat(item.getSubmittedBy()).isEqualTo("events@arts.example");
        });
    }

    @Test
    void queue_withOnlyASharedVehicleLayout_hasNoVenueOrOrganizer_andIsNot500() {
        SeatingReviewRow bus = new SeatingReviewRow(UUID.randomUUID(), UUID.randomUUID(), 1, 1, 18, 0, 0, 17,
                LocalDateTime.now(ZoneOffset.UTC), "ops@innbucks.co.zw", "65-seater coach",
                SeatingLayout.Kind.VEHICLE, null, null);
        when(versions.findReviewQueue(any())).thenReturn(new PageImpl<>(List.of(bus)));

        Page<ReviewQueueItemDTO> result = service.queue(officer, 0, 20);

        assertThat(result.getContent()).singleElement().satisfies(item -> {
            assertThat(item.getKind()).isEqualTo(SeatingLayout.Kind.VEHICLE);
            assertThat(item.getVenueName()).isNull();
            assertThat(item.getOrganizerName()).isNull();
            assertThat(item.getShared()).isTrue();
        });
    }

    @Test
    void cleanReason_dropsMarkupAndControls_andCaps() {
        assertThat(SeatingLayoutReviewService.cleanReason(null)).isNull();
        assertThat(SeatingLayoutReviewService.cleanReason(" \t ")).isNull();
        assertThat(SeatingLayoutReviewService.cleanReason("a\u0007b")).isEqualTo("a b");
        assertThat(SeatingLayoutReviewService.cleanReason("x".repeat(1200))).hasSize(1000);
    }
}
