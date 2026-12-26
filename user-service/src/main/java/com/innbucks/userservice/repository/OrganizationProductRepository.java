package com.innbucks.userservice.repository;

import com.innbucks.userservice.entity.OrganizationProduct;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrganizationProductRepository extends JpaRepository<OrganizationProduct, UUID> {

    List<OrganizationProduct> findByOrganizationId(UUID organizationId);

    List<OrganizationProduct> findByOrganizationIdIn(Collection<UUID> organizationIds);

    Optional<OrganizationProduct> findByOrganizationIdAndProduct(UUID organizationId, String product);

    /** The product row, locked, so a suspend and a reinstate (or an approval) queue. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query(
            "SELECT p FROM OrganizationProduct p WHERE p.organizationId = :org AND p.product = :product")
    Optional<OrganizationProduct> lockByOrganizationIdAndProduct(
            @org.springframework.data.repository.query.Param("org") UUID organizationId,
            @org.springframework.data.repository.query.Param("product") String product);
}
