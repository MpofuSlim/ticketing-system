package com.innbucks.eventservice.service;

import com.innbucks.eventservice.dto.seating.CopyLayoutRequestDTO;
import com.innbucks.eventservice.dto.seating.CreateLayoutRequestDTO;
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
import com.innbucks.eventservice.repository.VenueRepository;
import com.innbucks.eventservice.seating.LayoutContent;
import com.innbucks.eventservice.seating.LayoutFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The layout rules that need no database (TIC-33). The database side is SeatingLayoutApiPostgresIT. */
class SeatingLayoutServiceTest {

    private static final UUID ORGANIZER = UUID.randomUUID();
    private final SeatingCaller organizer = new SeatingCaller(ORGANIZER, false, false);
    private final SeatingCaller staff = new SeatingCaller(null, true, true);

    private SeatingLayoutRepository layouts;
    private SeatingLayoutVersionRepository versions;
    private VenueRepository venues;
    private SeatingLayoutService service;

    @BeforeEach
    void setUp() {
        layouts = mock(SeatingLayoutRepository.class);
        versions = mock(SeatingLayoutVersionRepository.class);
        venues = mock(VenueRepository.class);
        service = new SeatingLayoutService(layouts, versions, venues, new VenueService(venues, layouts),
                mock(SeatingLayoutImageRepository.class));
        when(layouts.save(any())).thenAnswer(i -> i.getArgument(0));
        when(versions.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        when(versions.findRowsByLayoutIds(any())).thenReturn(List.of());
    }

    private Venue venue(UUID owner) {
        Venue venue = Venue.builder().venueId(UUID.randomUUID()).name("Stadium").ownerOrganizerUuid(owner).build();
        when(venues.findById(venue.getVenueId())).thenReturn(Optional.of(venue));
        return venue;
    }

    private SeatingLayout layout(UUID owner) {
        SeatingLayout layout = SeatingLayout.builder().layoutId(UUID.randomUUID()).kind(SeatingLayout.Kind.VENUE)
                .venueId(UUID.randomUUID()).name("Football").ownerOrganizerUuid(owner).build();
        when(layouts.findById(layout.getLayoutId())).thenReturn(Optional.of(layout));
        when(layouts.lockById(layout.getLayoutId())).thenReturn(Optional.of(layout));
        return layout;
    }

    private SeatingLayoutVersion version(SeatingLayout layout, int number, SeatingLayoutVersion.Status status,
                                         long revision) {
        SeatingLayoutVersion version = SeatingLayoutVersion.builder().versionId(UUID.randomUUID())
                .layoutId(layout.getLayoutId()).number(number).status(status).revision(revision).build();
        version.setContent(LayoutFixtures.stadium());
        when(versions.findByLayoutIdAndNumber(layout.getLayoutId(), number)).thenReturn(Optional.of(version));
        when(versions.lockByLayoutIdAndNumber(layout.getLayoutId(), number)).thenReturn(Optional.of(version));
        when(versions.findById(version.getVersionId())).thenReturn(Optional.of(version));
        return version;
    }

    /** The stadium fixture as a request would carry it: a JSON tree. */
    @SuppressWarnings("unchecked")
    private static Object tree(LayoutContent content) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
            return json.readValue(json.writeValueAsString(content), Map.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void anOrganizer_createsItsOwnLayout_onASharedVenue_withADraftVersion1() {
        Venue shared = venue(null);
        var created = service.create(organizer,
                new CreateLayoutRequestDTO(null, shared.getVenueId(), " Football ", tree(LayoutFixtures.stadium())));
        assertThat(created.getName()).isEqualTo("Football");
        assertThat(created.getShared()).isFalse();
        assertThat(created.getEditable()).isTrue();
        verify(versions).saveAndFlush(any(SeatingLayoutVersion.class));
    }

    @Test
    void aVehicleLayout_hasNoVenue_andHoldsAVehicle() {
        var created = service.create(organizer, new CreateLayoutRequestDTO(SeatingLayout.Kind.VEHICLE, null,
                "Minibus 18", tree(LayoutFixtures.bus())));
        assertThat(created.getKind()).isEqualTo(SeatingLayout.Kind.VEHICLE);
        assertThat(created.getVenueId()).isNull();
        assertThat(created.getVenueName()).isNull();
        verify(versions).saveAndFlush(any(SeatingLayoutVersion.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPageOfOnlyVehicleLayouts_listsWithNoVenue_andIsNot500() {
        SeatingLayout bus = SeatingLayout.builder().layoutId(UUID.randomUUID()).kind(SeatingLayout.Kind.VEHICLE)
                .name("Minibus").ownerOrganizerUuid(ORGANIZER).build();
        when(layouts.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(bus)));

        var page = service.list(organizer, null, SeatingLayout.Kind.VEHICLE, 0, 20);

        assertThat(page.getContent()).singleElement().satisfies(dto -> {
            assertThat(dto.getKind()).isEqualTo(SeatingLayout.Kind.VEHICLE);
            assertThat(dto.getVenueName()).isNull();
        });
    }

    @Test
    void aVehicleLayout_withAVenue_orWithAVenueMap_isRefused() {
        Venue shared = venue(null);
        assertThatThrownBy(() -> service.create(organizer, new CreateLayoutRequestDTO(SeatingLayout.Kind.VEHICLE,
                shared.getVenueId(), "Minibus 18", tree(LayoutFixtures.bus()))))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("venueId", "A vehicle layout belongs to no venue. Leave it out."));
        assertThatThrownBy(() -> service.create(organizer, new CreateLayoutRequestDTO(SeatingLayout.Kind.VEHICLE,
                null, "Minibus 18", tree(LayoutFixtures.stadium()))))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("content.vehicle", "A vehicle layout needs its vehicle: its decks and their cells."));
        verify(layouts, never()).save(any());
    }

    @Test
    void aVenueLayout_needsAVenue_andCannotHoldAVehicle() {
        assertThatThrownBy(() -> service.create(organizer, new CreateLayoutRequestDTO(null, null, "Football",
                tree(LayoutFixtures.stadium()))))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("venueId", "Pick the venue this layout belongs to."));
        Venue shared = venue(null);
        assertThatThrownBy(() -> service.create(organizer, new CreateLayoutRequestDTO(null, shared.getVenueId(),
                "Football", tree(LayoutFixtures.bus()))))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors()).containsEntry("content.vehicle",
                        "A venue layout has gates and sections, not a vehicle. Create a VEHICLE layout instead."));
    }

    @Test
    void aSharedVehicleLayout_isCopiedIntoAVehicleLayoutOfItsOwn_withNoVenue() {
        SeatingLayout shared = SeatingLayout.builder().layoutId(UUID.randomUUID()).kind(SeatingLayout.Kind.VEHICLE)
                .name("65-seater coach").build();
        when(layouts.findById(shared.getLayoutId())).thenReturn(Optional.of(shared));
        SeatingLayoutVersion approved = SeatingLayoutVersion.builder().versionId(UUID.randomUUID())
                .layoutId(shared.getLayoutId()).number(1).status(SeatingLayoutVersion.Status.APPROVED).build();
        approved.setContent(LayoutFixtures.bus());
        when(versions.findById(approved.getVersionId())).thenReturn(Optional.of(approved));

        var copy = service.copy(organizer, new CopyLayoutRequestDTO(approved.getVersionId(), null, null));
        assertThat(copy.getKind()).isEqualTo(SeatingLayout.Kind.VEHICLE);
        assertThat(copy.getVenueId()).isNull();
        assertThat(copy.getName()).isEqualTo("65-seater coach (copy)");

        assertThatThrownBy(() -> service.copy(organizer,
                new CopyLayoutRequestDTO(approved.getVersionId(), null, UUID.randomUUID())))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("venueId", "A vehicle layout belongs to no venue. Leave it out."));
    }

    @Test
    void aVehicleDraft_cannotBeSavedWithAVenueMap() {
        SeatingLayout layout = SeatingLayout.builder().layoutId(UUID.randomUUID()).kind(SeatingLayout.Kind.VEHICLE)
                .name("Minibus").ownerOrganizerUuid(ORGANIZER).build();
        when(layouts.findById(layout.getLayoutId())).thenReturn(Optional.of(layout));
        SeatingLayoutVersion draft = SeatingLayoutVersion.builder().versionId(UUID.randomUUID())
                .layoutId(layout.getLayoutId()).number(1).status(SeatingLayoutVersion.Status.DRAFT).revision(0L).build();
        draft.setContent(LayoutFixtures.bus());
        when(versions.lockByLayoutIdAndNumber(layout.getLayoutId(), 1)).thenReturn(Optional.of(draft));
        assertThatThrownBy(() -> service.saveDraft(organizer, layout.getLayoutId(), 1, 0L,
                tree(LayoutFixtures.stadium())))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors()).containsKey("content.vehicle"));
    }

    @Test
    void aSharedLayout_goesOnASharedVenue_only() {
        Venue organizersOwn = venue(ORGANIZER);
        assertThatThrownBy(() -> service.create(staff, new CreateLayoutRequestDTO(null, organizersOwn.getVenueId(),
                "Football", tree(LayoutFixtures.stadium()))))
                .isInstanceOf(FieldErrorsException.class)
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("venueId", "A shared layout goes on a shared venue."));
    }

    @Test
    void anotherOrganizersVenue_isTheSameAsAMissingOne() {
        Venue theirs = venue(UUID.randomUUID());
        assertThatThrownBy(() -> service.create(organizer, new CreateLayoutRequestDTO(null, theirs.getVenueId(),
                "Football", tree(LayoutFixtures.stadium()))))
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("venueId", "Venue not found."));
    }

    @Test
    void mapProblems_areKeyedFromTheRequestBody() {
        Venue shared = venue(null);
        Map<String, Object> empty = Map.of("sections", List.of());
        assertThatThrownBy(() -> service.create(organizer,
                new CreateLayoutRequestDTO(null, shared.getVenueId(), "Football", empty)))
                .satisfies(e -> assertThat(((FieldErrorsException) e).getErrors())
                        .containsEntry("content.sections", "A layout needs at least one section."));
    }

    @Test
    void aSave_withAStaleRevision_is409_andChangesNothing() {
        SeatingLayout mine = layout(ORGANIZER);
        version(mine, 1, SeatingLayoutVersion.Status.DRAFT, 4);
        assertThatThrownBy(() -> service.saveDraft(organizer, mine.getLayoutId(), 1, 3,
                tree(LayoutFixtures.stadium())))
                .isInstanceOf(ApiProblemException.class)
                .satisfies(e -> {
                    ApiProblemException problem = (ApiProblemException) e;
                    assertThat(problem.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(problem.getErrorCode()).isEqualTo("LAYOUT_CHANGED");
                    assertThat(problem.getExtra()).containsEntry("revision", 4L);
                });
        verify(versions, never()).saveAndFlush(any());
    }

    @Test
    void onlyADraft_isSavedOrDeleted() {
        SeatingLayout mine = layout(ORGANIZER);
        version(mine, 1, SeatingLayoutVersion.Status.APPROVED, 0);
        assertThatThrownBy(() -> service.saveDraft(organizer, mine.getLayoutId(), 1, 0,
                tree(LayoutFixtures.stadium())))
                .isInstanceOf(ApiProblemException.class)
                .satisfies(e -> assertThat(((ApiProblemException) e).getErrorCode()).isEqualTo("VERSION_NOT_DRAFT"));
        assertThatThrownBy(() -> service.deleteDraft(organizer, mine.getLayoutId(), 1))
                .isInstanceOf(ApiProblemException.class)
                .satisfies(e -> assertThat(((ApiProblemException) e).getErrorCode()).isEqualTo("VERSION_NOT_DRAFT"));
    }

    @Test
    void aNewDraft_isRefused_whileOneIsOpen() {
        SeatingLayout mine = layout(ORGANIZER);
        SeatingLayoutVersion open = version(mine, 2, SeatingLayoutVersion.Status.DRAFT, 0);
        when(versions.findOpenVersion(mine.getLayoutId())).thenReturn(Optional.of(open));
        assertThatThrownBy(() -> service.startDraft(organizer, mine.getLayoutId(), null))
                .isInstanceOf(ApiProblemException.class)
                .satisfies(e -> assertThat(((ApiProblemException) e).getErrorCode())
                        .isEqualTo("OPEN_VERSION_EXISTS"));
    }

    @Test
    void anOrganizer_neverChangesOrSeesTheDraftsOfASharedLayout() {
        SeatingLayout shared = layout(null);
        version(shared, 1, SeatingLayoutVersion.Status.APPROVED, 0);
        version(shared, 2, SeatingLayoutVersion.Status.DRAFT, 0);

        assertThat(service.getVersion(organizer, shared.getLayoutId(), 1).getContent()).isNotNull();
        assertThatThrownBy(() -> service.getVersion(organizer, shared.getLayoutId(), 2))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.rename(organizer, shared.getLayoutId(), "Mine"))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void anOrganizer_copiesAnApprovedSharedVersion_intoALayoutOfItsOwn() {
        Venue sharedVenue = venue(null);
        SeatingLayout shared = layout(null);
        shared.setVenueId(sharedVenue.getVenueId());
        SeatingLayoutVersion approved = version(shared, 1, SeatingLayoutVersion.Status.APPROVED, 0);

        var copy = service.copy(organizer, new CopyLayoutRequestDTO(approved.getVersionId(), null, null));

        assertThat(copy.getName()).isEqualTo("Football (copy)");
        assertThat(copy.getShared()).isFalse();
        assertThat(copy.getCopiedFromVersionId()).isEqualTo(approved.getVersionId());
        assertThat(copy.getVenueId()).isEqualTo(sharedVenue.getVenueId());
    }

    @Test
    void aSharedDraft_cannotBeCopiedByAnOrganizer() {
        SeatingLayout shared = layout(null);
        SeatingLayoutVersion draft = version(shared, 1, SeatingLayoutVersion.Status.DRAFT, 0);
        assertThatThrownBy(() -> service.copy(organizer, new CopyLayoutRequestDTO(draft.getVersionId(), null, null)))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void thePublicRead_answersApprovedVersionsOnly_withoutWorkFields() {
        SeatingLayout shared = layout(null);
        SeatingLayoutVersion approved = version(shared, 1, SeatingLayoutVersion.Status.APPROVED, 7);
        SeatingLayoutVersion draft = version(shared, 2, SeatingLayoutVersion.Status.DRAFT, 0);

        var answer = service.approved(approved.getVersionId());
        assertThat(answer.getRevision()).isNull();
        assertThat(answer.getContent()).isNotNull();
        assertThatThrownBy(() -> service.approved(draft.getVersionId())).isInstanceOf(NotFoundException.class);
    }
}
