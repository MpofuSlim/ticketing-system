package com.innbucks.seatservice.service;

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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V15 on real Postgres, in databases of its own so each case can stop at V14
 * first: the ticket types that already exist get their sections, in the order
 * they were listed, and only deleted ones lose their seat rows. And the
 * statement that puts seat rows back for the image before it.
 */
@Testcontainers(disabledWithoutDocker = true)
@EnabledIf("com.innbucks.seatservice.testsupport.PostgresIntegrationTestBase#isDockerAvailable")
class SeatCategorySectionsMigrationPostgresIT {

    @SuppressWarnings("resource")
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("seat_sections_it")
            .withUsername("seat")
            .withPassword("seat");

    /** Sections per ticket type as the image before V15 counts them: SeatRepository.countSections. */
    private static final String FROM_SEAT_ROWS = """
            SELECT row_label || ' ' || COUNT(*) || ' ' || COALESCE(MAX(section_image_url), '-')
              FROM seats WHERE category_id = ? GROUP BY row_label ORDER BY MIN(created_at), row_label
            """;
    private static final String FROM_SECTIONS = """
            SELECT label || ' ' || seat_count || ' ' || COALESCE(image_url, '-')
              FROM seat_category_sections WHERE category_id = ? ORDER BY position
            """;

    @BeforeAll
    static void start() {
        POSTGRES.start();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    private static PGSimpleDataSource database(String name) {
        new JdbcTemplate(dataSource(POSTGRES.getDatabaseName())).execute("CREATE DATABASE " + name);
        return dataSource(name);
    }

    private static PGSimpleDataSource dataSource(String name) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + name));
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        return ds;
    }

    private static void migrateTo(PGSimpleDataSource ds, String version) {
        Flyway.configure().dataSource(ds).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(version)).load().migrate();
    }

    private static UUID ticketType(JdbcTemplate jdbc, String name, int seats, boolean deleted) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO seat_categories (id, event_id, name, price, total_seats, available_seats, deleted, "
                + "created_at) VALUES (?, ?, ?, 10.00, ?, ?, ?, NOW())", id, UUID.randomUUID(), name, seats, seats,
                deleted);
        return id;
    }

    private static void seatRows(JdbcTemplate jdbc, UUID ticketType, String section, int seats, String image,
                                 String createdAt) {
        jdbc.update("INSERT INTO seats (id, category_id, row_label, section_image_url, seat_number, status, version, "
                + "created_at) SELECT gen_random_uuid(), ?, ?, ?, n, 'AVAILABLE', 0, CAST(? AS timestamp) "
                + "FROM generate_series(1, ?) n", ticketType, section, image, createdAt, seats);
    }

    private static int seatRowsOf(JdbcTemplate jdbc, UUID ticketType) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM seats WHERE category_id = ?", Integer.class, ticketType);
    }

    @Test
    void theTicketTypesThatExist_getTheirSections_asTheyReadBefore() {
        PGSimpleDataSource ds = database("backfill");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        migrateTo(ds, "14");
        UUID vip = ticketType(jdbc, "VIP", 10, false);
        seatRows(jdbc, vip, "STAND", 5, null, "2026-10-01 09:00:00.001");
        seatRows(jdbc, vip, "BOX", 3, "https://cdn.example.com/box.png", "2026-10-01 09:00:00.002");
        seatRows(jdbc, vip, "LAWN", 2, null, "2026-10-01 09:00:00.003");
        // Two sections stamped at the same instant: the label decides, as it did.
        UUID general = ticketType(jdbc, "General", 7, false);
        seatRows(jdbc, general, "B", 4, null, "2026-10-01 10:00:00");
        seatRows(jdbc, general, "A", 3, null, "2026-10-01 10:00:00");
        UUID deleted = ticketType(jdbc, "Old", 4, true);
        seatRows(jdbc, deleted, "A", 4, null, "2026-10-01 08:00:00");
        List<String> vipBefore = jdbc.queryForList(FROM_SEAT_ROWS, String.class, vip);
        List<String> generalBefore = jdbc.queryForList(FROM_SEAT_ROWS, String.class, general);

        migrateTo(ds, "15");

        assertThat(jdbc.queryForList(FROM_SECTIONS, String.class, vip)).isEqualTo(vipBefore)
                .containsExactly("STAND 5 -", "BOX 3 https://cdn.example.com/box.png", "LAWN 2 -");
        assertThat(jdbc.queryForList(FROM_SECTIONS, String.class, general)).isEqualTo(generalBefore)
                .containsExactly("A 3 -", "B 4 -");
        assertThat(jdbc.queryForList("SELECT position FROM seat_category_sections WHERE category_id = ? ORDER BY 1",
                Integer.class, vip)).containsExactly(0, 1, 2);
        // The rows of a ticket type on sale stay for the image before this one;
        // a deleted one's go, and its sections are kept.
        assertThat(seatRowsOf(jdbc, vip)).isEqualTo(10);
        assertThat(seatRowsOf(jdbc, general)).isEqualTo(7);
        assertThat(seatRowsOf(jdbc, deleted)).isZero();
        assertThat(jdbc.queryForList(FROM_SECTIONS, String.class, deleted)).containsExactly("A 4 -");
    }

    @Test
    void beforeGoingBack_theTicketTypesMadeSince_getTheRowsTheOlderImageReads() throws Exception {
        PGSimpleDataSource ds = database("rollback");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        migrateTo(ds, "14");
        UUID before = ticketType(jdbc, "VIP", 2, false);
        seatRows(jdbc, before, "A", 2, null, "2026-10-01 09:00:00");
        migrateTo(ds, "15");
        UUID since = ticketType(jdbc, "General", 8, false);
        UUID deletedSince = ticketType(jdbc, "Old", 1, true);
        jdbc.update("""
                INSERT INTO seat_category_sections (id, category_id, position, label, seat_count, image_url) VALUES
                 (gen_random_uuid(), ?, 0, 'STAND', 5, NULL),
                 (gen_random_uuid(), ?, 1, 'BOX', 3, 'https://cdn.example.com/box.png'),
                 (gen_random_uuid(), ?, 0, 'A', 1, NULL)
                """, since, since, deletedSince);
        String putBack = Files.readString(Path.of("..", "scripts", "restore-seat-rows.sql"));

        assertThat(jdbc.update(putBack)).isEqualTo(8);
        assertThat(jdbc.update(putBack)).as("a second run changes nothing").isZero();

        assertThat(jdbc.queryForList(FROM_SEAT_ROWS, String.class, since))
                .isEqualTo(jdbc.queryForList(FROM_SECTIONS, String.class, since))
                .containsExactly("STAND 5 -", "BOX 3 https://cdn.example.com/box.png");
        assertThat(jdbc.queryForList("SELECT seat_number FROM seats WHERE category_id = ? AND row_label = 'BOX' "
                + "ORDER BY 1", Integer.class, since)).containsExactly(1, 2, 3);
        assertThat(seatRowsOf(jdbc, before)).isEqualTo(2);
        assertThat(seatRowsOf(jdbc, deletedSince)).isZero();
    }
}
