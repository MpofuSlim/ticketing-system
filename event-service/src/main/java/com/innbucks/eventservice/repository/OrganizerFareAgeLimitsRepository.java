package com.innbucks.eventservice.repository;

import com.innbucks.eventservice.entity.OrganizerFareAgeLimits;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface OrganizerFareAgeLimitsRepository extends JpaRepository<OrganizerFareAgeLimits, UUID> {
}
