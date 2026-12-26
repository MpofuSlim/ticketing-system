package com.innbucks.userservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A person a ticketing suspension was placed on (V63): somebody who ran the
 * business's ticketing at the moment it was suspended
 * ({@code ServiceSuspensionService.reachOf}). Their organizer role is withheld
 * until it is reinstated ({@code ServiceSuspensionFilter}), whatever happens to
 * the membership meanwhile. Removed on reinstate, and with the business or the
 * account.
 */
@Entity
@Table(name = "suspended_organizers")
@IdClass(SuspendedOrganizer.Key.class)
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SuspendedOrganizer {

    @Id
    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Id
    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "suspended_at", nullable = false, updatable = false)
    private LocalDateTime suspendedAt;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Key implements Serializable {
        private UUID organizationId;
        private Long userId;
    }
}
