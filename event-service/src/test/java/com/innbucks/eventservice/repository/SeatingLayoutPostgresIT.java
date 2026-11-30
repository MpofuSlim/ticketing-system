package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.SeatingLayout;
import com.innbucks.eventservice.entity.SeatingLayoutVersion;
import com.innbucks.eventservice.entity.Venue;
import com.innbucks.eventservice.exception.FieldErrorsException;
import com.innbucks.eventservice.seating.LayoutContent;
import com.innbucks.eventservice.seating.LayoutFixtures;
import com.innbucks.eventservice.seating.SeatKeys;
import com.innbucks.eventservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The seating layout catalogue (V28, TIC-1) against real Postgres: the
 * entities match the schema, an approved version can never change or be
 * deleted (the trigger, whoever asks), only a draft's document can be edited,
 * a layout has at most one version being worked on, and the CHECKs hold.
 * Not transactional: each refused statement runs in its own transaction.
 */
class SeatingLayoutPostgresIT extends PostgresIntegrationTestBase {

    @Autowired VenueRepository venues;
    @Autowired SeatingLayoutRepository layouts;
    @Autowired SeatingLayoutVersionRepository versions;
    @Autowired JdbcTemplate jdbc;

    private SeatingLayout layout() {
        Venue venue = venues.saveAndFlush(Venue.builder().venueId(UUID.randomUUID())
                .name("National Sports Stadium").city("Harare").latitude(-17.82).longitude(31.01).build());
        return layouts.saveAndFlush(SeatingLayout.builder().layoutId(UUID.randomUUID())
                .kind(SeatingLayout.Kind.VENUE).venueId(venue.getVenueId()).name("Football").build());
    }

    private SeatingLayoutVersion draft(SeatingLayout layout) {
        SeatingLayoutVersion version = SeatingLayoutVersion.builder().versionId(UUID.randomUUID())
                .layoutId(layout.getLayoutId()).number(versions.nextNumber(layout.getLayoutId()))
                .status(SeatingLayoutVersion.Status.DRAFT).build();
        version.setContent(LayoutFixtures.stadium());
        return versions.saveAndFlush(version);
    }

    /** Through review, as the trigger (V29) requires: DRAFT, then SUBMITTED, then APPROVED. */
    private SeatingLayoutVersion approved(SeatingLayout layout) {
        SeatingLayoutVersion version = draft(layout);
        version.setStatus(SeatingLayoutVersion.Status.SUBMITTED);
        version = versions.saveAndFlush(version);
        version.setStatus(SeatingLayoutVersion.Status.APPROVED);
        return versions.saveAndFlush(version);
    }

    @Test
    void aVersion_storesItsDocument_andItsCounts() {
        SeatingLayout layout = layout();
        SeatingLayoutVersion saved = draft(layout);

        SeatingLayoutVersion read = versions.findById(saved.getVersionId()).orElseThrow();
        assertThat(read.getNumber()).isEqualTo(1);
        assertThat(read.getSchemaVersion()).isEqualTo(LayoutContent.SCHEMA_VERSION);
        assertThat(read.layout()).isEqualTo(LayoutFixtures.stadium());
        assertThat(List.of(read.getSectionCount(), read.getSeatCount(), read.getUnitCount(),
                read.getStandingCapacity(), read.getTotalCapacity())).containsExactly(3, 29, 2, 500, 640);
        assertThat(SeatKeys.all(read.layout())).contains("N1:A:1", "VIP:T2");
        assertThat(read.getCreatedAt()).isNotNull();
        assertThat(versions.findOpenVersion(layout.getLayoutId())).map(SeatingLayoutVersion::getVersionId)
                .contains(saved.getVersionId());
    }

    @Test
    void anInvalidDocument_neverReachesTheRow() {
        SeatingLayoutVersion version = SeatingLayoutVersion.builder().versionId(UUID.randomUUID())
                .layoutId(layout().getLayoutId()).number(1).status(SeatingLayoutVersion.Status.DRAFT).build();
        assertThatThrownBy(() -> version.setContent(new LayoutContent(null, null, List.of())))
                .isInstanceOf(FieldErrorsException.class);
        assertThat(version.getContent()).isNull();
    }

    @Test
    void aDraft_canBeEdited() {
        SeatingLayoutVersion version = draft(layout());
        LayoutContent smaller = new LayoutContent(null, LayoutFixtures.stadium().gates(),
                List.of(LayoutFixtures.stadium().sections().get(1)));
        version.setContent(smaller);
        versions.saveAndFlush(version);
        assertThat(versions.findById(version.getVersionId()).orElseThrow().getSectionCount()).isEqualTo(1);
    }

    @Test
    void anApprovedVersion_neverChanges_whoeverAsks() {
        SeatingLayoutVersion version = approved(layout());
        UUID id = version.getVersionId();

        assertThatThrownBy(() -> jdbc.update("UPDATE seating_layout_versions SET content = '{}' WHERE version_id = ?", id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("An approved seating layout version can never change");
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE seating_layout_versions SET status = 'DRAFT' WHERE version_id = ?", id))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE seating_layout_versions SET decided_by = 'someone' WHERE version_id = ?", id))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM seating_layout_versions WHERE version_id = ?", id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("An approved seating layout version can never change");

        assertThat(versions.findById(id).orElseThrow().layout()).isEqualTo(LayoutFixtures.stadium());
    }

    @Test
    void aSubmittedVersion_keepsItsDocument_butItsReviewCanMove() {
        SeatingLayoutVersion version = draft(layout());
        jdbc.update("UPDATE seating_layout_versions SET status = 'SUBMITTED' WHERE version_id = ?", version.getVersionId());

        assertThatThrownBy(() -> jdbc.update("UPDATE seating_layout_versions SET content = '{}' WHERE version_id = ?",
                version.getVersionId()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("Only a draft seating layout version can be edited");
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_layout_versions SET image_key = 'k', image_width = 10,"
                + " image_height = 10 WHERE version_id = ?", version.getVersionId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_layout_versions SET number = 7 WHERE version_id = ?",
                version.getVersionId()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("never moves");

        // A rejection always says why.
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_layout_versions SET status = 'REJECTED' WHERE version_id = ?",
                version.getVersionId()))
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbc.update("UPDATE seating_layout_versions SET status = 'REJECTED', rejection_reason = 'Gate 3 is missing'"
                + " WHERE version_id = ?", version.getVersionId())).isEqualTo(1);
    }

    @Test
    void review_movesOnlyForward_andADecisionIsFinal() {
        SeatingLayoutVersion version = draft(layout());
        UUID id = version.getVersionId();

        // A draft is never decided without being submitted, and only a draft is deleted.
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_layout_versions SET status = 'APPROVED' WHERE version_id = ?",
                id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("can't go from DRAFT to APPROVED");
        jdbc.update("UPDATE seating_layout_versions SET status = 'SUBMITTED' WHERE version_id = ?", id);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM seating_layout_versions WHERE version_id = ?", id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("Only a draft seating layout version can be deleted");
        // Withdraw and submit again are allowed.
        assertThat(jdbc.update("UPDATE seating_layout_versions SET status = 'DRAFT' WHERE version_id = ?", id))
                .isEqualTo(1);
        jdbc.update("UPDATE seating_layout_versions SET status = 'SUBMITTED' WHERE version_id = ?", id);

        jdbc.update("UPDATE seating_layout_versions SET status = 'REJECTED', rejection_reason = 'Gate 3 is missing',"
                + " decided_by = 'reviewer@innbucks.co.zw', decided_at = now() WHERE version_id = ?", id);
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_layout_versions SET decided_by = 'someone' WHERE version_id = ?",
                id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("A rejected seating layout version can never change");
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_layout_versions SET status = 'SUBMITTED' WHERE version_id = ?",
                id))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM seating_layout_versions WHERE version_id = ?", id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("A rejected seating layout version can never change");
    }

    @Test
    void aLayout_hasOneVersionBeingWorkedOn_atATime() {
        SeatingLayout layout = layout();
        draft(layout);
        assertThatThrownBy(() -> draft(layout)).isInstanceOf(DataAccessException.class);

        // Once it is approved, the next draft is version 2.
        SeatingLayout other = layout();
        approved(other);
        SeatingLayoutVersion next = draft(other);
        assertThat(next.getNumber()).isEqualTo(2);
        assertThat(versions.findFirstByLayoutIdAndStatusOrderByNumberDesc(other.getLayoutId(),
                SeatingLayoutVersion.Status.APPROVED)).map(SeatingLayoutVersion::getNumber).contains(1);
        assertThat(versions.findByLayoutIdOrderByNumberDesc(other.getLayoutId()))
                .extracting(SeatingLayoutVersion::getNumber).containsExactly(2, 1);
    }

    @Test
    void theChecksHold() {
        // A venue layout belongs to a venue; a vehicle layout to none.
        assertThatThrownBy(() -> layouts.saveAndFlush(SeatingLayout.builder().layoutId(UUID.randomUUID())
                .kind(SeatingLayout.Kind.VENUE).name("No venue").build()))
                .isInstanceOf(DataAccessException.class);
        UUID venueId = layout().getVenueId();
        assertThatThrownBy(() -> layouts.saveAndFlush(SeatingLayout.builder().layoutId(UUID.randomUUID())
                .kind(SeatingLayout.Kind.VEHICLE).venueId(venueId).name("Bus in a stadium").build()))
                .isInstanceOf(DataAccessException.class);
        assertThat(layouts.saveAndFlush(SeatingLayout.builder().layoutId(UUID.randomUUID())
                .kind(SeatingLayout.Kind.VEHICLE).name("60-seater, 2+2").build()).getVersion()).isZero();

        // Coordinates come in pairs, on the globe.
        assertThatThrownBy(() -> venues.saveAndFlush(Venue.builder().venueId(UUID.randomUUID())
                .name("Half a pin").latitude(-17.8).build()))
                .isInstanceOf(DataAccessException.class);

        // An image is all three columns or none.
        SeatingLayoutVersion version = draft(layout());
        assertThatThrownBy(() -> jdbc.update("UPDATE seating_layout_versions SET image_key = 'k' WHERE version_id = ?",
                version.getVersionId()))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void theVenueList_isAnOrganizersOwnPlusInnBucksShared() {
        UUID organizer = UUID.randomUUID();
        Venue shared = venues.saveAndFlush(Venue.builder().venueId(UUID.randomUUID()).name("Shared arena").build());
        Venue mine = venues.saveAndFlush(Venue.builder().venueId(UUID.randomUUID()).name("My hall")
                .ownerOrganizerUuid(organizer).build());
        Venue theirs = venues.saveAndFlush(Venue.builder().venueId(UUID.randomUUID()).name("Their hall")
                .ownerOrganizerUuid(UUID.randomUUID()).build());

        List<UUID> visible = venues.findVisibleTo(organizer).stream().map(Venue::getVenueId).toList();
        assertThat(visible).contains(shared.getVenueId(), mine.getVenueId()).doesNotContain(theirs.getVenueId());
    }
}
