package com.innbucks.userservice.repository;

import com.innbucks.userservice.entity.OrganizationMember;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrganizationMemberRepository extends JpaRepository<OrganizationMember, UUID> {

    List<OrganizationMember> findByUserId(Long userId);

    boolean existsByUserId(Long userId);

    Optional<OrganizationMember> findByOrganizationIdAndUserId(UUID organizationId, Long userId);

    List<OrganizationMember> findByOrganizationIdOrderByCreatedAtAsc(UUID organizationId);

    List<OrganizationMember> findByOrganizationIdAndRoleIn(UUID organizationId,
                                                          Collection<OrganizationMember.Role> roles);

    long countByOrganizationIdAndRole(UUID organizationId, OrganizationMember.Role role);

    List<OrganizationMember> findByOrganizationIdInAndRole(Collection<UUID> organizationIds,
                                                          OrganizationMember.Role role);

    /**
     * Of these accounts, the ones that also belong to another business whose
     * ticketing is on: an ACTIVE organization with an ACTIVE ticketing product.
     */
    @Query("""
            SELECT DISTINCT m.userId FROM OrganizationMember m, OrganizationProduct p, Organization o
            WHERE m.userId IN :userIds
              AND m.organizationId <> :org
              AND o.id = m.organizationId
              AND o.status = com.innbucks.userservice.entity.Organization.Status.ACTIVE
              AND p.organizationId = m.organizationId
              AND p.product = 'ticketing'
              AND p.status = com.innbucks.userservice.entity.OrganizationProduct.Status.ACTIVE
            """)
    List<Long> findInAnotherTicketingBusiness(@Param("org") UUID organizationId,
                                              @Param("userIds") Collection<Long> userIds);
}
