package com.innbucks.userservice.security;

import com.innbucks.userservice.entity.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FC-85: the one answer to "is this a bank support-portal agent's account?". */
class SupportPortalAgentsTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SupportPortalAgents agents = new SupportPortalAgents(jdbc);

    @Test
    @DisplayName("the reserved domain and every subdomain of it, in any case, with trailing dots or spaces")
    void reservedEmail() {
        assertThat(SupportPortalAgents.isReservedEmail("ag-1042@bank.support-portal.invalid")).isTrue();
        assertThat(SupportPortalAgents.isReservedEmail("AG-1042@BANK.SUPPORT-PORTAL.INVALID")).isTrue();
        assertThat(SupportPortalAgents.isReservedEmail("x@support-portal.invalid")).isTrue();
        assertThat(SupportPortalAgents.isReservedEmail("x@a.b.support-portal.invalid.")).isTrue();
        assertThat(SupportPortalAgents.isReservedEmail("  x@bank.support-portal.invalid ")).isTrue();
        assertThat(SupportPortalAgents.isReservedEmail("\"a@b\"@bank.support-portal.invalid")).isTrue();

        assertThat(SupportPortalAgents.isReservedEmail("x@notsupport-portal.invalid")).isFalse();
        assertThat(SupportPortalAgents.isReservedEmail("x@support-portal.invalid.example.com")).isFalse();
        assertThat(SupportPortalAgents.isReservedEmail("x@bank.example")).isFalse();
        assertThat(SupportPortalAgents.isReservedEmail("+263771234567")).isFalse();
        assertThat(SupportPortalAgents.isReservedEmail(null)).isFalse();
    }

    @Test
    @DisplayName("an account on the reserved domain is an agent without asking the database")
    void agentByAddress() {
        User u = User.builder().id(77L).email("ag-1042@bank.support-portal.invalid").build();
        assertThat(agents.isAgent(u)).isTrue();
        verify(jdbc, never()).queryForObject(anyString(), eq(Boolean.class), eq(77L));
    }

    @Test
    @DisplayName("an account linked in support_portal_agents is an agent whatever its address")
    void agentByLink() {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(77L))).thenReturn(true);
        assertThat(agents.isAgent(User.builder().id(77L).email("someone@bank.example").build())).isTrue();
        assertThat(agents.isAgent(User.builder().id(78L).email("someone@bank.example").build())).isFalse();
        assertThat(agents.isAgent(User.builder().email("someone@bank.example").build())).isFalse();
        assertThat(agents.isAgent(null)).isFalse();
    }

    @Test
    @DisplayName("a request's subject: the reserved address, or an email linked to an agent; a phone never is")
    void agentSubject() {
        assertThat(agents.isAgentSubject("ag-1042@bank.support-portal.invalid")).isTrue();
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("ag-7@bank.example"))).thenReturn(true);
        assertThat(agents.isAgentSubject("ag-7@bank.example")).isTrue();
        assertThat(agents.isAgentSubject("agent.one@innbucks.co.zw")).isFalse();
        assertThat(agents.isAgentSubject("+263771234567")).isFalse();
        assertThat(agents.isAgentSubject(" ")).isFalse();
        assertThat(agents.isAgentSubject(null)).isFalse();
        verify(jdbc, never()).queryForObject(anyString(), eq(Boolean.class), eq("+263771234567"));
    }
}
