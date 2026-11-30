package com.innbucks.eventservice.service;

import com.innbucks.eventservice.dto.seating.VenueDTO;
import com.innbucks.eventservice.dto.seating.VenueRequestDTO;
import com.innbucks.eventservice.entity.Venue;
import com.innbucks.eventservice.exception.ApiProblemException;
import com.innbucks.eventservice.exception.FieldErrorsException;
import com.innbucks.eventservice.exception.ForbiddenException;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.repository.SeatingLayoutRepository;
import com.innbucks.eventservice.repository.VenueRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Venues (TIC-33): an organizer's own, and InnBucks' shared catalogue. An
 * organizer lists its own plus the shared ones and changes only its own; a
 * staff writer creates shared ones and may change any (see {@link SeatingCaller}).
 * A deleted venue is soft-deleted, and only once no layout is left on it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class VenueService {

    static final String NOT_FOUND = "Venue not found";

    private final VenueRepository venues;
    private final SeatingLayoutRepository layouts;

    @Transactional
    public VenueDTO create(SeatingCaller caller, VenueRequestDTO request) {
        Venue venue = Venue.builder()
                .venueId(UUID.randomUUID())
                .ownerOrganizerUuid(caller.ownerOfNew())
                .build();
        apply(venue, request);
        venues.save(venue);
        log.info("Venue created venueId={} shared={}", venue.getVenueId(), venue.getOwnerOrganizerUuid() == null);
        return toDto(venue, caller);
    }

    @Transactional(readOnly = true)
    public Page<VenueDTO> list(SeatingCaller caller, String search, int page, int size) {
        String pattern = search == null || search.isBlank() ? "%"
                : "%" + escapeLike(search.trim().toLowerCase(Locale.ROOT)) + "%";
        PageRequest paging = PageRequest.of(page, size);
        Page<Venue> found;
        if (caller.staffReader()) {
            found = venues.searchAll(pattern, paging);
        } else if (caller.organizerUuid() != null) {
            found = venues.searchVisibleTo(caller.organizerUuid(), pattern, paging);
        } else {
            throw new ForbiddenException("Your session has no organizer account. Sign in again.");
        }
        return found.map(v -> toDto(v, caller));
    }

    @Transactional(readOnly = true)
    public VenueDTO get(SeatingCaller caller, UUID venueId) {
        return toDto(visible(caller, venueId), caller);
    }

    @Transactional
    public VenueDTO update(SeatingCaller caller, UUID venueId, VenueRequestDTO request) {
        Venue venue = changeable(caller, venueId);
        apply(venue, request);
        venues.save(venue);
        return toDto(venue, caller);
    }

    @Transactional
    public void delete(SeatingCaller caller, UUID venueId) {
        Venue venue = changeable(caller, venueId);
        long left = layouts.countByVenueIdAndDeletedAtIsNull(venueId);
        if (left > 0) {
            throw new ApiProblemException(HttpStatus.CONFLICT, "VENUE_IN_USE",
                    "This venue still has layouts. Delete them first.", Map.of("layouts", left));
        }
        venue.setDeletedAt(LocalDateTime.now(ZoneOffset.UTC));
        venues.save(venue);
        log.info("Venue deleted venueId={}", venueId);
    }

    /** A venue the caller may see, not deleted; anything else is the same 404. */
    Venue visible(SeatingCaller caller, UUID venueId) {
        Venue venue = venues.findById(venueId).orElseThrow(() -> new NotFoundException(NOT_FOUND));
        if (venue.getDeletedAt() != null || !caller.maySee(venue.getOwnerOrganizerUuid())) {
            throw new NotFoundException(NOT_FOUND);
        }
        return venue;
    }

    private Venue changeable(SeatingCaller caller, UUID venueId) {
        Venue venue = visible(caller, venueId);
        if (!caller.mayChange(venue.getOwnerOrganizerUuid())) {
            throw new ForbiddenException("Only InnBucks can change a shared venue.");
        }
        return venue;
    }

    private static void apply(Venue venue, VenueRequestDTO request) {
        if ((request.getLatitude() == null) != (request.getLongitude() == null)) {
            throw new FieldErrorsException(Map.of(request.getLatitude() == null ? "latitude" : "longitude",
                    "Send the latitude and the longitude together, or neither."));
        }
        venue.setName(request.getName().trim());
        venue.setCity(blankToNull(request.getCity()));
        venue.setAddress(blankToNull(request.getAddress()));
        venue.setLatitude(request.getLatitude());
        venue.setLongitude(request.getLongitude());
    }

    static VenueDTO toDto(Venue venue, SeatingCaller caller) {
        return VenueDTO.builder()
                .venueId(venue.getVenueId())
                .name(venue.getName())
                .city(venue.getCity())
                .address(venue.getAddress())
                .latitude(venue.getLatitude())
                .longitude(venue.getLongitude())
                .shared(venue.getOwnerOrganizerUuid() == null)
                .ownerOrganizerUuid(caller.staffReader() ? venue.getOwnerOrganizerUuid() : null)
                .editable(caller.mayChange(venue.getOwnerOrganizerUuid()))
                .createdAt(venue.getCreatedAt())
                .updatedAt(venue.getUpdatedAt())
                .build();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** A typed % or _ is literal. Postgres' default LIKE escape is the backslash. */
    static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
