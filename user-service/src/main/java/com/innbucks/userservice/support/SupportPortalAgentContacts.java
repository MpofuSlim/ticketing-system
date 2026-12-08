package com.innbucks.userservice.support;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * The real contact details of a bank support-portal agent (TIC-158,
 * {@code support_portal_agents}). Their account's email is synthetic, so the
 * support self-action rule must compare the customer against THESE instead:
 * an agent must never act on their own InnBucks account.
 */
@Component
public class SupportPortalAgentContacts {

    public record Contacts(String email, String phone) {}

    private final JdbcTemplate jdbc;

    public SupportPortalAgentContacts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Empty when the account is not a portal agent. */
    public Optional<Contacts> find(long userId) {
        List<Contacts> rows = jdbc.query(
                "SELECT contact_email, contact_phone FROM support_portal_agents WHERE user_id = ?",
                (rs, i) -> new Contacts(rs.getString(1), rs.getString(2)), userId);
        return rows.stream().findFirst();
    }
}
