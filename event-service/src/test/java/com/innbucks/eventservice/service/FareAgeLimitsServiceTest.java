package com.innbucks.eventservice.service;

import com.innbucks.eventservice.dto.FareAgeLimitsDTO;
import com.innbucks.eventservice.dto.SetFareAgeLimitsRequestDTO;
import com.innbucks.eventservice.entity.OrganizerFareAgeLimits;
import com.innbucks.eventservice.exception.BadRequestException;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.repository.EventRepository;
import com.innbucks.eventservice.repository.OrganizerFareAgeLimitsRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FareAgeLimitsServiceTest {

    private final OrganizerFareAgeLimitsRepository repo = mock(OrganizerFareAgeLimitsRepository.class);
    private final EventRepository events = mock(EventRepository.class);
    private final FareAgeLimitsService service = new FareAgeLimitsService(repo, events);
    private final UUID organizer = UUID.randomUUID();

    private static SetFareAgeLimitsRequestDTO request(int infant, int child) {
        SetFareAgeLimitsRequestDTO r = new SetFareAgeLimitsRequestDTO();
        r.setInfantMaxAge(infant);
        r.setChildMaxAge(child);
        return r;
    }

    @Test
    void noRow_meansTheDefaults_infantUnder2_child2to11() {
        when(repo.findById(organizer)).thenReturn(Optional.empty());
        FareAgeLimitsDTO page = service.forEventPage(organizer);
        assertThat(page.isDefaults()).isTrue();
        assertThat(page.getInfantMaxAge()).isEqualTo(1);
        assertThat(page.getChildMinAge()).isEqualTo(2);
        assertThat(page.getChildMaxAge()).isEqualTo(11);
        assertThat(page.getOrganizerUuid()).isNull();
        assertThat(service.forEventPage(null).isDefaults()).isTrue();
    }

    @Test
    void theOrganizersOwnRow_isShown_childStartsAboveTheInfantLimit() {
        when(repo.findById(organizer)).thenReturn(Optional.of(OrganizerFareAgeLimits.builder()
                .organizerUuid(organizer).infantMaxAge((short) 2).childMaxAge((short) 15).updatedBy("ops").build()));
        FareAgeLimitsDTO page = service.forEventPage(organizer);
        assertThat(page.isDefaults()).isFalse();
        assertThat(page.getChildMinAge()).isEqualTo(3);
        assertThat(page.getUpdatedBy()).isNull();
        assertThat(service.get(organizer, false).getUpdatedBy()).isNull();
        assertThat(service.get(organizer, true).getUpdatedBy()).isEqualTo("ops");
    }

    @Test
    void aChildMustBeOlderThanAnInfant() {
        assertThatThrownBy(() -> service.set(organizer, request(3, 3), "me", false))
                .isInstanceOf(BadRequestException.class);
        verify(repo, never()).save(any());
    }

    @Test
    void staffMayOnlySetForAnOrganizerWithEvents() {
        when(events.existsByTenantUserUuidAndDeletedFalse(organizer)).thenReturn(false);
        assertThatThrownBy(() -> service.set(organizer, request(1, 11), "ops", true))
                .isInstanceOf(NotFoundException.class).hasMessage("Organizer not found");
        verify(repo, never()).save(any());
    }
}
