package com.innbucks.userservice.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins V63's backfill against real Postgres: a ticketing suspension already in
 * force when the migration runs is put on the people who own the business then,
 * and on nobody else. Plain Flyway in a container of its own, stopped at V62 and
 * seeded, which a booted context (migrate to latest) cannot do.
 */
@Testcontainers(disabledWithoutDocker = true)
@EnabledIf("com.innbucks.userservice.testsupport.PostgresIntegrationTestBase#isDockerAvailable")
class SuspendedOrganizersMigrationPostgresIT {

    private static final UUID SUSPENDED = UUID.fromString("7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e51");
    private static final UUID SUSPENDED_NO_DATE = UUID.fromString("7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e52");
    private static final UUID TICKETING_ACTIVE = UUID.fromString("7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e53");
    private static final UUID LOYALTY_SUSPENDED = UUID.fromString("7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e54");

    @SuppressWarnings("resource")
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("suspended_organizers_it")
            .withUsername("user_svc")
            .withPassword("user_svc");

    @BeforeAll
    static void start() {
        POSTGRES.start();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    private static Flyway flyway(PGSimpleDataSource ds, String target) {
        return Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .placeholders(Map.of("innbucks_country", "ZW"))
                .target(MigrationVersion.fromVersion(target))
                .load();
    }

    private static List<String> listed(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT organization_id || ' ' || user_id FROM suspended_organizers ORDER BY 1
                """, String.class);
    }

    @Test
    void theOwnersOfABusinessWhoseTicketingIsSuspended_areListed_andNobodyElse() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(POSTGRES.getJdbcUrl());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        flyway(ds, "62").migrate();
        for (int id = 1; id <= 5; id++) {
            jdbc.update("""
                    INSERT INTO users (id, first_name, last_name, email, password, home_country, active, approved, created_at)
                    VALUES (?, 'Rudo', 'Moyo', ?, 'x', 'ZW', true, true, now())
                    """, id, "person" + id + "@moyo.example");
        }
        business(jdbc, SUSPENDED, "ticketing", "SUSPENDED", "2026-12-01 08:00:00", Map.of(1, "OWNER", 2, "OWNER", 3, "ADMIN"));
        business(jdbc, SUSPENDED_NO_DATE, "ticketing", "SUSPENDED", null, Map.of(1, "OWNER", 4, "STAFF"));
        business(jdbc, TICKETING_ACTIVE, "ticketing", "ACTIVE", null, Map.of(4, "OWNER"));
        business(jdbc, LOYALTY_SUSPENDED, "loyalty", "SUSPENDED", "2026-12-01 08:00:00", Map.of(5, "OWNER"));

        flyway(ds, "63").migrate();

        assertThat(listed(jdbc)).containsExactly(SUSPENDED + " 1", SUSPENDED + " 2", SUSPENDED_NO_DATE + " 1");
        assertThat(jdbc.queryForObject("SELECT to_char(suspended_at, 'YYYY-MM-DD HH24:MI') FROM suspended_organizers "
                + "WHERE organization_id = ? AND user_id = 1", String.class, SUSPENDED)).isEqualTo("2026-12-01 08:00");

        // A row goes with the account, and with the business.
        jdbc.update("DELETE FROM users WHERE id = 2");
        jdbc.update("DELETE FROM organizations WHERE id = ?", SUSPENDED_NO_DATE);
        assertThat(listed(jdbc)).containsExactly(SUSPENDED + " 1");
    }

    private static void business(JdbcTemplate jdbc, UUID id, String product, String status, String suspendedAt,
                                 Map<Integer, String> people) {
        jdbc.update("INSERT INTO organizations (id, name, status, created_at) VALUES (?, 'Moyo Fresh Foods', 'ACTIVE', now())", id);
        jdbc.update("""
                INSERT INTO organization_products (id, organization_id, product, status, created_at, suspended_at)
                VALUES (gen_random_uuid(), ?, ?, ?, now(), ?::timestamp)
                """, id, product, status, suspendedAt);
        people.forEach((person, role) -> jdbc.update("""
                INSERT INTO organization_members (id, organization_id, user_id, role, created_at)
                VALUES (gen_random_uuid(), ?, ?, ?, now())
                """, id, person, role));
    }
}
