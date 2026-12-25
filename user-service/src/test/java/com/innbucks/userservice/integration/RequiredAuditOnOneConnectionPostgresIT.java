package com.innbucks.userservice.integration;

import com.innbucks.userservice.entity.AuditEvent;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.AuditEventRepository;
import com.innbucks.userservice.service.AuditEventType;
import com.innbucks.userservice.testsupport.SessionRevocationItSupport;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A change with a REQUIRED audit row needs ONE pooled connection, not two
 * (real Postgres, the real pool, the real HTTP surface): the row is written in
 * the change's own transaction, on the connection it already holds.
 *
 * <p>The pool is made small by holding most of its connections, so the first
 * case is not a race: with one connection free there is none for a second one.
 */
class RequiredAuditOnOneConnectionPostgresIT extends SessionRevocationItSupport {

    @Autowired private DataSource dataSource;
    @Autowired private AuditEventRepository auditEvents;

    private final List<Connection> held = new ArrayList<>();

    @AfterEach
    void giveTheConnectionsBack() throws SQLException {
        for (Connection c : held) {
            c.close();
        }
    }

    /** Leaves exactly {@code free} of the pool's connections for the service. */
    private void leaveFree(int free) throws SQLException {
        int max = dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize();
        for (int i = 0; i < max - free; i++) {
            held.add(dataSource.getConnection());
        }
    }

    private static UsernamePasswordAuthenticationToken platformOwner() {
        return new UsernamePasswordAuthenticationToken(ADMIN_EMAIL, null,
                List.of(new SimpleGrantedAuthority("shop-staff:password:reset")));
    }

    private User cashier() {
        return users.save(User.builder()
                .firstName("Rudo").lastName("Chari")
                .email("cashier-" + unique() + "@example.com")
                .phoneNumber(phone())
                .password(passwordEncoder.encode(PASSWORD))
                .roles(User.roleNames(User.Role.SHOP_USER))
                .loyaltyMerchantId(UUID.randomUUID()).loyaltyShopId(UUID.randomUUID())
                .active(true).approved(true)
                .build());
    }

    private int switchStaff(User target, String action) throws Exception {
        return mockMvc.perform(post("/admin/shop-staff/{userUuid}/" + action, target.getUserUuid())
                .with(authentication(platformOwner()))).andReturn().getResponse().getStatus();
    }

    private List<String> rowsAbout(User target) {
        return auditEvents.findAll().stream()
                .filter(e -> target.getUserUuid().toString().equals(e.getTargetId()))
                .map(AuditEvent::getEventType)
                .toList();
    }

    @Test
    @DisplayName("switching shop staff off and on works with a single free connection")
    void aRequiredAudit_needsNoSecondConnection() throws Exception {
        User cashier = cashier();
        leaveFree(1);

        mockMvc.perform(post("/admin/shop-staff/{userUuid}/deactivate", cashier.getUserUuid())
                .with(authentication(platformOwner()))).andExpect(status().isOk());
        mockMvc.perform(post("/admin/shop-staff/{userUuid}/reactivate", cashier.getUserUuid())
                .with(authentication(platformOwner()))).andExpect(status().isOk());

        assertThat(users.findById(cashier.getId()).orElseThrow().isActive()).isTrue();
        assertThat(rowsAbout(cashier)).containsExactlyInAnyOrder(
                AuditEventType.SHOP_STAFF_DEACTIVATED.name(), AuditEventType.SHOP_STAFF_REACTIVATED.name());
    }

    @Test
    @DisplayName("more switch-offs at once than there are free connections all finish")
    void aBurst_neverWaitsForItself() throws Exception {
        int burst = 8;
        List<User> cashiers = new ArrayList<>();
        for (int i = 0; i < burst; i++) {
            cashiers.add(cashier());
        }
        leaveFree(4);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(burst);
        List<Integer> answers = new ArrayList<>();
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (User cashier : cashiers) {
                results.add(pool.submit(() -> {
                    start.await();
                    return switchStaff(cashier, "deactivate");
                }));
            }
            start.countDown();
            for (Future<Integer> f : results) {
                answers.add(f.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(answers).hasSize(burst).containsOnly(200);
        for (User cashier : cashiers) {
            assertThat(users.findById(cashier.getId()).orElseThrow().isActive()).isFalse();
            assertThat(rowsAbout(cashier)).containsExactly(AuditEventType.SHOP_STAFF_DEACTIVATED.name());
        }
    }
}
