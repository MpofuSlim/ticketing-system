package com.innbucks.bookingservice.seating;

import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.UUID;

/** The holds record (TIC-7): save and read only, never change or delete. */
public interface SeatHoldEventRepository extends Repository<SeatHoldEvent, UUID> {

    SeatHoldEvent save(SeatHoldEvent event);

    List<SeatHoldEvent> findByEventIdOrderByAtDesc(UUID eventId, Pageable page);
}
