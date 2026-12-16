package com.innbucks.userservice.integration;

import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.notification.UserNotificationDispatcher;
import com.innbucks.userservice.service.AuditContext;
import com.innbucks.userservice.service.RegistrationExpiryJob;
import com.innbucks.userservice.service.SquattedPhoneRelease;
import com.innbucks.userservice.testsupport.SessionRevocationItSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TIC-186 against real Postgres: a proven phone is taken back from a
 * registration never approved (and never from an approved one), the number is
 * then free for its owner, and registrations nobody approved within 30 days
 * are rejected through the ordinary path. Same mocked beans as
 * {@code RegistrationRejectionPostgresIT}, so the two share one context.
 */
class SquattedPhoneAndExpiryPostgresIT extends SessionRevocationItSupport {

    @MockitoBean LoyaltyServiceClient loyalty;
    @MockitoBean UserNotificationDispatcher dispatcher;

    @Autowired JdbcTemplate jdbc;
    @Autowired SquattedPhoneRelease squattedPhones;
    @Autowired RegistrationExpiryJob expiryJob;

    @BeforeEach
    void innRewardsKnowsNoMerchant() {
        reset(loyalty, dispatcher);
        when(loyalty.merchantIdsForOrganizationIfKnown(any())).thenReturn(Optional.of(List.of()));
    }

    private User registered(String phone) throws Exception {
        String email = "owner-" + unique() + "@showtime-events.co.zw";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("firstName", "Rumbi");
        body.put("lastName", "Moyo");
        body.put("phoneNumber", phone);
        body.put("email", email);
        body.put("country", "Zimbabwe");
        body.put("defaultServices", List.of("ticketing"));
        body.put("isBusiness", true);
        body.put("businessName", "Showtime Events");
        body.put("businessAddress", "5 Leopold Takawira St, Bulawayo");
        body.put("businessEmail", "hello-" + unique() + "@showtime-events.co.zw");
        body.put("bpoNumber", "2001-" + (100_000 + ThreadLocalRandom.current().nextInt(899_999)));
        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))).andExpect(status().isCreated());
        User user = users.findByEmail(email).orElseThrow();
        assertThat(user.isApproved()).isFalse();
        return user;
    }

    private boolean release(User holder, String phone) {
        return Boolean.TRUE.equals(tx().execute(s -> squattedPhones.releaseIfSquatted(
                users.findById(holder.getId()).orElseThrow(), phone, SquattedPhoneRelease.VIA_GATE,
                AuditContext.none())));
    }

    @Test
    @DisplayName("a registration never approved gives the number back; the registration stays, stamped")
    void anUnapprovedRegistration_losesTheProvenNumber() throws Exception {
        String phone = phone();
        User squatter = registered(phone);

        assertThat(release(squatter, phone)).isTrue();

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT phone_number, phone_released_at, approved FROM users WHERE id = ?", squatter.getId());
        assertThat(row.get("phone_number")).isNull();
        assertThat(row.get("phone_released_at")).isNotNull();
        assertThat(row.get("approved")).isEqualTo(false);
        assertThat(users.findByPhoneNumber(phone)).isEmpty();
        // The number is free: its owner's own account can now hold it.
        tx().executeWithoutResult(s -> users.saveAndFlush(User.builder()
                .firstName("Customer").lastName("Pending").phoneNumber(phone).password("x")
                .roles(User.roleNames(User.Role.CUSTOMER)).active(true).approved(true).homeCountry("ZW").build()));
        assertThat(users.findByPhoneNumber(phone)).isPresent();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE event_type = ? AND target_id = ?",
                Long.class, "REGISTRATION_PHONE_RELEASED", String.valueOf(squatter.getUserUuid()))).isEqualTo(1L);
    }

    @Test
    @DisplayName("an approved account keeps its number")
    void anApprovedAccount_keepsItsNumber() throws Exception {
        String phone = phone();
        User owner = registered(phone);
        mockMvc.perform(put("/admin/users/{id}/active", owner.getId()).with(authentication(admin()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\":true}")).andExpect(status().isOk());

        assertThat(release(owner, phone)).isFalse();

        assertThat(jdbc.queryForObject("SELECT phone_number FROM users WHERE id = ?", String.class, owner.getId()))
                .isEqualTo(phone);
    }

    @Test
    @DisplayName("a registration older than 30 days is rejected and told; a newer one stays")
    void oldRegistrations_expire_andNewOnesStay() throws Exception {
        User old = registered(phone());
        User recent = registered(phone());
        jdbc.update("UPDATE users SET created_at = ? WHERE id = ?",
                LocalDateTime.now(ZoneOffset.UTC).minusDays(31), old.getId());

        expiryJob.expire();

        assertThat(users.findById(old.getId())).isEmpty();
        assertThat(users.findById(recent.getId())).isPresent();
        verify(dispatcher, timeout(5_000)).dispatch(eq(old.getEmail()), anyString(), anyString(),
                contains("It was not approved within 30 days."));
        assertThat(jdbc.queryForObject("SELECT actor_id FROM audit_events WHERE event_type = ? AND target_id = ?",
                String.class, "USER_REGISTRATION_REJECTED", String.valueOf(old.getUserUuid())))
                .isEqualTo("system:registration-expiry");
    }
}
