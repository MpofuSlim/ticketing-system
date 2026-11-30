package com.innbucks.eventservice.service;

import com.innbucks.eventservice.exception.ForbiddenException;
import com.innbucks.eventservice.security.AuthenticatedCaller;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Who is asking, for venues and seating layouts (TIC-33).
 *
 * <ul>
 *   <li><b>Staff reader:</b> SUPER_ADMIN, PRODUCT_MANAGER or PRODUCT_OFFICER
 *       ({@link AuthenticatedCaller#isPlatformStaff}): sees every venue and
 *       layout, drafts included.</li>
 *   <li><b>Staff writer:</b> SUPER_ADMIN or PRODUCT_MANAGER, the set that may
 *       act on anyone's event: keeps InnBucks' shared catalogue and may change
 *       any organizer's. Never PRODUCT_OFFICER (read-only).</li>
 *   <li><b>Organizer:</b> the token's {@code organizerUuid}: sees its own and
 *       the shared catalogue's approved versions, changes only its own.</li>
 * </ul>
 * No new permission (owner decision, 2026-11-30): event-service authorizes on
 * these role names, like publish, series and review.
 */
public record SeatingCaller(UUID organizerUuid, boolean staffReader, boolean staffWriter, String actor) {

    /** Longest name recorded as who submitted or decided (the column is 255). */
    static final int ACTOR_MAX = 254;

    public SeatingCaller(UUID organizerUuid, boolean staffReader, boolean staffWriter) {
        this(organizerUuid, staffReader, staffWriter, null);
    }

    public static SeatingCaller of(Authentication authentication) {
        Set<String> roles = authentication == null ? Set.of() : authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).filter(Objects::nonNull).collect(Collectors.toSet());
        boolean writer = roles.contains("ROLE_SUPER_ADMIN") || roles.contains("ROLE_PRODUCT_MANAGER");
        UUID organizer = roles.contains("ROLE_EVENT_ORGANIZER") ? AuthenticatedCaller.organizerUuid(authentication)
                : null;
        return new SeatingCaller(organizer, AuthenticatedCaller.isPlatformStaff(authentication), writer,
                actorOf(authentication));
    }

    /** Who is acting, for {@code submitted_by} / {@code decided_by}: the token's name (an email for staff). */
    private static String actorOf(Authentication authentication) {
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            return null;
        }
        String name = authentication.getName().trim();
        return name.length() <= ACTOR_MAX ? name : name.substring(0, ACTOR_MAX);
    }

    /** May see something owned by {@code owner} (null = InnBucks' shared catalogue). */
    public boolean maySee(UUID owner) {
        return staffReader || owner == null || owner.equals(organizerUuid);
    }

    /** May see a draft or other unapproved version of something owned by {@code owner}. */
    public boolean maySeeUnapproved(UUID owner) {
        return staffReader || (owner != null && owner.equals(organizerUuid));
    }

    /** May change something owned by {@code owner}. */
    public boolean mayChange(UUID owner) {
        return staffWriter || (owner != null && owner.equals(organizerUuid));
    }

    /**
     * Who owns what this caller creates: null (shared) for a staff writer, the
     * organizer otherwise. A caller who is neither is refused.
     */
    public UUID ownerOfNew() {
        if (staffWriter) {
            return null;
        }
        if (organizerUuid == null) {
            throw new ForbiddenException("Your session has no organizer account. Sign in again.");
        }
        return organizerUuid;
    }
}
