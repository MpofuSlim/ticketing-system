package com.innbucks.eventservice.service;

import com.innbucks.eventservice.dto.FareAgeLimitsDTO;
import com.innbucks.eventservice.dto.SetFareAgeLimitsRequestDTO;
import com.innbucks.eventservice.entity.OrganizerFareAgeLimits;
import com.innbucks.eventservice.exception.BadRequestException;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.repository.EventRepository;
import com.innbucks.eventservice.repository.OrganizerFareAgeLimitsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * An organizer's age limits for the Child and Infant fares (TIC-75, owner
 * decision 2026-12-02: one setting per organizer, for all their events). The
 * fares themselves are per ticket type in seat-service; these limits only say
 * who counts as a child or an infant, and are shown to buyers, never checked
 * at booking.
 */
@Service
@RequiredArgsConstructor
public class FareAgeLimitsService {

    /** An infant on a lap is under 2 (aged 0 or 1) unless the organizer says otherwise. */
    public static final int DEFAULT_INFANT_MAX_AGE = 1;
    /** A child is 2 to 11 unless the organizer says otherwise. */
    public static final int DEFAULT_CHILD_MAX_AGE = 11;

    private final OrganizerFareAgeLimitsRepository repository;
    private final EventRepository eventRepository;

    /** The limits an organizer's buyers see: their own, else the defaults. Never null. */
    @Transactional(readOnly = true)
    public FareAgeLimitsDTO forEventPage(UUID organizerUuid) {
        OrganizerFareAgeLimits row = organizerUuid == null ? null : repository.findById(organizerUuid).orElse(null);
        return row == null
                ? limits(DEFAULT_INFANT_MAX_AGE, DEFAULT_CHILD_MAX_AGE, true)
                : limits(row.getInfantMaxAge(), row.getChildMaxAge(), false);
    }

    /** The organizer's settings screen. {@code staffView} adds who set them. */
    @Transactional(readOnly = true)
    public FareAgeLimitsDTO get(UUID organizerUuid, boolean staffView) {
        OrganizerFareAgeLimits row = repository.findById(organizerUuid).orElse(null);
        FareAgeLimitsDTO dto = row == null
                ? limits(DEFAULT_INFANT_MAX_AGE, DEFAULT_CHILD_MAX_AGE, true)
                : limits(row.getInfantMaxAge(), row.getChildMaxAge(), false);
        dto.setOrganizerUuid(organizerUuid);
        if (row != null) {
            dto.setUpdatedAt(row.getUpdatedAt());
            if (staffView) dto.setUpdatedBy(row.getUpdatedBy());
        }
        return dto;
    }

    /**
     * Sets an organizer's limits. {@code byStaff} = InnBucks staff acting for
     * the organizer, who must then own at least one event (a row under an id
     * that owns nothing would never be read).
     */
    @Transactional
    public FareAgeLimitsDTO set(UUID organizerUuid, SetFareAgeLimitsRequestDTO request, String actor,
                                boolean byStaff) {
        int infant = request.getInfantMaxAge();
        int child = request.getChildMaxAge();
        if (infant >= child) {
            throw new BadRequestException("childMaxAge must be above infantMaxAge: a child is older than an "
                    + "infant on a lap.");
        }
        if (byStaff && !eventRepository.existsByTenantUserUuidAndDeletedFalse(organizerUuid)) {
            throw new NotFoundException("Organizer not found");
        }
        OrganizerFareAgeLimits row = repository.findById(organizerUuid)
                .orElseGet(() -> OrganizerFareAgeLimits.builder().organizerUuid(organizerUuid).build());
        row.setInfantMaxAge((short) infant);
        row.setChildMaxAge((short) child);
        row.setUpdatedAt(LocalDateTime.now(ZoneOffset.UTC));
        row.setUpdatedBy(actor);
        repository.save(row);
        return get(organizerUuid, byStaff);
    }

    /** Back to the defaults: the organizer's own row is removed. Doing it twice changes nothing. */
    @Transactional
    public FareAgeLimitsDTO reset(UUID organizerUuid, boolean byStaff) {
        repository.findById(organizerUuid).ifPresent(repository::delete);
        return get(organizerUuid, byStaff);
    }

    private static FareAgeLimitsDTO limits(int infantMax, int childMax, boolean defaults) {
        return FareAgeLimitsDTO.builder()
                .infantMaxAge(infantMax)
                .childMinAge(infantMax + 1)
                .childMaxAge(childMax)
                .defaults(defaults)
                .build();
    }
}
