package com.innbucks.userservice.repository;

import com.innbucks.userservice.entity.SuspendedOrganizer;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface SuspendedOrganizerRepository extends JpaRepository<SuspendedOrganizer, SuspendedOrganizer.Key> {

    /**
     * Whether a ticketing suspension is on this account: a business whose
     * ticketing is SUSPENDED now lists it. The product's own status is read too,
     * so a row left behind by a build that does not know this table withholds
     * nothing once the service is ACTIVE again.
     *
     * <p>A suspended business that lists nobody was suspended by such a build
     * (during a rollout, or after a rollback). There it reaches the current
     * OWNERs, as that build had it.
     */
    @Query("""
            SELECT COUNT(p) > 0 FROM OrganizationProduct p
            WHERE p.product = 'ticketing'
              AND p.status = com.innbucks.userservice.entity.OrganizationProduct.Status.SUSPENDED
              AND (EXISTS (SELECT 1 FROM SuspendedOrganizer s
                           WHERE s.organizationId = p.organizationId AND s.userId = :userId)
                   OR (NOT EXISTS (SELECT 1 FROM SuspendedOrganizer o WHERE o.organizationId = p.organizationId)
                       AND EXISTS (SELECT 1 FROM OrganizationMember m
                                   WHERE m.organizationId = p.organizationId AND m.userId = :userId
                                     AND m.role = com.innbucks.userservice.entity.OrganizationMember.Role.OWNER)))
            """)
    boolean isSuspended(@Param("userId") Long userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM SuspendedOrganizer s WHERE s.organizationId = :org")
    int deleteByOrganization(@Param("org") UUID organizationId);
}
