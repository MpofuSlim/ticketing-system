package com.innbucks.userservice.security;

import com.innbucks.userservice.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * The ONE answer to "is this a bank support-portal agent's account?" (FC-61,
 * FC-85). Every rule that keeps those accounts to the portal asks here, so they
 * cannot disagree about who an agent is.
 *
 * <p>An agent's account is created by {@code SupportPortalService} at the
 * agent's first token, with an unusable password, under a synthetic address
 * {@code <agent>@<portal>.support-portal.invalid}, and linked in
 * {@code support_portal_agents}. It signs in ONLY through
 * {@code POST /auth/support-portal/token} (the portal key, an allow-listed
 * address and the bank's signed note). Owner decision, 2026-12-08 (FC-85):
 * forgot-password sends it nothing, reset-password refuses it, the password
 * login refuses it like an unknown identifier, the mint refuses it as a
 * backstop, and the unbound {@code /admin/device-security} writes refuse it.
 *
 * <p>An account is an agent when EITHER holds:
 * <ul>
 *   <li>its email sits on {@link #RESERVED_DOMAIN} or a subdomain of it (no
 *       other path can write such an address: {@code StaffEligibility}
 *       reserves it at every self-service email writer); or</li>
 *   <li>a {@code support_portal_agents} row links it.</li>
 * </ul>
 * Either alone is enough, so an account that lost one marker still counts.
 */
@Component
public class SupportPortalAgents {

    /** Every agent account's address is {@code <agent>@<portal>.support-portal.invalid}. */
    public static final String RESERVED_DOMAIN = "support-portal.invalid";

    private final JdbcTemplate jdbc;

    public SupportPortalAgents(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * True when {@code email}'s domain is {@link #RESERVED_DOMAIN} or a subdomain
     * of it, ignoring case, surrounding whitespace and trailing dots — the same
     * reading {@code StaffEmailPolicy.isReserved} gives the staff domains.
     */
    public static boolean isReservedEmail(String email) {
        if (email == null) return false;
        String address = email.strip();
        int at = address.lastIndexOf('@');
        if (at < 0) return false;
        String domain = address.substring(at + 1).toLowerCase(Locale.ROOT);
        while (domain.endsWith(".")) domain = domain.substring(0, domain.length() - 1);
        return domain.equals(RESERVED_DOMAIN) || domain.endsWith("." + RESERVED_DOMAIN);
    }

    /** True when {@code user} is a support-portal agent's account. */
    public boolean isAgent(User user) {
        if (user == null) return false;
        if (isReservedEmail(user.getEmail())) return true;
        return user.getId() != null && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM support_portal_agents WHERE user_id = ?)", Boolean.class,
                user.getId()));
    }

    /**
     * True when a request's authenticated subject (the token's {@code sub}: an
     * email, or a phone for a phone-only account) names a support-portal agent's
     * account. Agent tokens always carry the account's email as their subject.
     */
    public boolean isAgentSubject(String subject) {
        if (subject == null || subject.isBlank()) return false;
        if (isReservedEmail(subject)) return true;
        if (subject.indexOf('@') < 0) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM support_portal_agents a JOIN users u ON u.id = a.user_id "
                        + "WHERE u.email = ?)", Boolean.class, subject));
    }
}
