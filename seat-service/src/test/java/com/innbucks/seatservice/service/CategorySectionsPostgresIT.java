package com.innbucks.seatservice.service;

import com.innbucks.seatservice.client.BookingServiceClient;
import com.innbucks.seatservice.client.EventServiceClient;
import com.innbucks.seatservice.dto.CreateCategoryRequestDTO;
import com.innbucks.seatservice.dto.CreateCategoryResponseDTO;
import com.innbucks.seatservice.dto.EventLookupDTO;
import com.innbucks.seatservice.dto.SectionSeatConfigDTO;
import com.innbucks.seatservice.exception.ConflictException;
import com.innbucks.seatservice.testsupport.PostgresIntegrationTestBase;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

/**
 * Ticket types on real Postgres since V15: one row a section and none a seat,
 * so the largest costs what the smallest does; the event's limits; and what a
 * delete leaves behind.
 */
class CategorySectionsPostgresIT extends PostgresIntegrationTestBase {

    @MockitoBean private BookingServiceClient bookingServiceClient;
    @MockitoBean private EventServiceClient eventServiceClient;

    @Autowired private SeatCategoryService service;
    @Autowired private CategorySections sections;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory emf;

    private final UUID event = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        clean();
        when(eventServiceClient.fetchEvent(any(), any())).thenReturn(Optional.of(
                EventLookupDTO.builder().eventId(event).totalCapacity(Integer.MAX_VALUE).build()));
        when(bookingServiceClient.fetchActiveCountsByCategories(anyCollection())).thenReturn(Optional.of(Map.of()));
        when(bookingServiceClient.fetchSeatingByCategories(anyCollection())).thenReturn(Optional.of(Map.of()));
    }

    @AfterEach
    void tearDown() {
        clean();
    }

    private void clean() {
        jdbc.update("DELETE FROM seats");
        jdbc.update("DELETE FROM seat_categories");
    }

    private static CreateCategoryRequestDTO request(UUID event, String name, SectionSeatConfigDTO... sections) {
        CreateCategoryRequestDTO request = new CreateCategoryRequestDTO();
        request.setEventId(event);
        request.setName(name);
        request.setPrice(new BigDecimal("20.00"));
        request.setSections(List.of(sections));
        return request;
    }

    private static SectionSeatConfigDTO[] fiveSectionsOf(int seats) {
        List<SectionSeatConfigDTO> five = new ArrayList<>();
        for (String label : List.of("E", "D", "C", "B", "A")) {
            five.add(CategorySections.section(label, seats, null));
        }
        return five.toArray(SectionSeatConfigDTO[]::new);
    }

    private int rows(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    @Test
    void halfAMillionSeats_costWhatFiveDo_andWriteNoSeatRow() {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();

        stats.clear();
        UUID small = service.createCategory(request(event, "Small", fiveSectionsOf(1))).getSeatCategoryId();
        long smallCost = stats.getPrepareStatementCount();
        stats.clear();
        CreateCategoryResponseDTO large = service.createCategory(request(event, "Large", fiveSectionsOf(100_000)));
        long largeCost = stats.getPrepareStatementCount();

        assertThat(largeCost).isEqualTo(smallCost).isLessThanOrEqualTo(12);
        assertThat(large.getAvailableSeats()).isEqualTo(500_000);
        assertThat(rows("SELECT COUNT(*) FROM seats")).isZero();
        assertThat(sections.of(List.of(small, large.getSeatCategoryId())))
                .containsEntry(small, List.of(fiveSectionsOf(1)))
                .containsEntry(large.getSeatCategoryId(), List.of(fiveSectionsOf(100_000)));

        CreateCategoryResponseDTO listed = service.getCategoriesByEvent(event).stream()
                .filter(c -> c.getName().equals("Large")).findFirst().orElseThrow();
        assertThat(listed.getSections()).isEqualTo(List.of(fiveSectionsOf(100_000)));
        assertThat(listed.getAvailableSeats()).isEqualTo(500_000);
    }

    @Test
    void anEventHasAtMostAHundredTicketTypes_andADeletedOneMakesRoom() {
        jdbc.update("INSERT INTO seat_categories (id, event_id, name, price, total_seats, available_seats, deleted) "
                + "SELECT gen_random_uuid(), ?, 'Type ' || n, 10.00, 1, 1, FALSE FROM generate_series(1, 99) n", event);

        UUID hundredth = service.createCategory(request(event, "Last", CategorySections.section("A", 1, null)))
                .getSeatCategoryId();
        assertThatThrownBy(() -> service.createCategory(
                request(event, "One more", CategorySections.section("A", 1, null))))
                .isInstanceOf(ConflictException.class)
                .hasMessage("This event already has 100 ticket types, and an event can have at most 100.");

        service.deleteCategory(hundredth);
        assertThat(service.createCategory(request(event, "One more", CategorySections.section("A", 1, null)))
                .getName()).isEqualTo("One more");
        // Another event is not counted.
        assertThat(service.createCategory(request(UUID.randomUUID(), "VIP", CategorySections.section("A", 1, null)))
                .getName()).isEqualTo("VIP");
    }

    @Test
    void anEventHasAtMostFiveHundredSections_acrossItsTicketTypes() {
        for (int i = 1; i <= 5; i++) {
            UUID id = service.createCategory(request(event, "Stand " + i, CategorySections.section("A", 1, null)))
                    .getSeatCategoryId();
            jdbc.update("INSERT INTO seat_category_sections (id, category_id, position, label, seat_count) "
                    + "SELECT gen_random_uuid(), ?, n, 'S' || n, 1 FROM generate_series(1, 97) n", id);
        }

        assertThatThrownBy(() -> service.createCategory(request(event, "Eleven more", elevenSections())))
                .isInstanceOf(ConflictException.class)
                .hasMessage("This event's ticket types already have 490 sections. Adding 11 more would pass the most "
                        + "an event can have, which is 500.");
        assertThat(rows("SELECT COUNT(*) FROM seat_categories WHERE event_id = ?", event)).isEqualTo(5);
    }

    private static SectionSeatConfigDTO[] elevenSections() {
        List<SectionSeatConfigDTO> eleven = new ArrayList<>();
        for (int n = 1; n <= 11; n++) {
            eleven.add(CategorySections.section("B" + n, 1, null));
        }
        return eleven.toArray(SectionSeatConfigDTO[]::new);
    }

    @Test
    void deletingATicketType_dropsTheSeatRowsItStillHas_andNoOthers() {
        UUID gone = service.createCategory(request(event, "Gone", CategorySections.section("A", 3, null)))
                .getSeatCategoryId();
        UUID stays = service.createCategory(request(event, "Stays", CategorySections.section("A", 2, null)))
                .getSeatCategoryId();
        // As the image before V15 left them.
        jdbc.update("INSERT INTO seats (id, category_id, row_label, seat_number, status, version, created_at) "
                + "SELECT gen_random_uuid(), s.category_id, s.label, n, 'AVAILABLE', 0, NOW() "
                + "FROM seat_category_sections s CROSS JOIN LATERAL generate_series(1, s.seat_count) n");

        service.deleteCategory(gone);

        assertThat(rows("SELECT COUNT(*) FROM seats WHERE category_id = ?", gone)).isZero();
        assertThat(rows("SELECT COUNT(*) FROM seats WHERE category_id = ?", stays)).isEqualTo(2);
        assertThat(service.getCategoriesByEvent(event)).extracting(CreateCategoryResponseDTO::getName)
                .containsExactly("Stays");
        assertThat(sections.of(List.of(gone))).as("its sections are kept").containsKey(gone);
    }

    @Test
    void aTicketTypeMadeByTheImageBefore_whileThisOneRollsOut_isListedFromItsSeatRows() {
        UUID byThisImage = service.createCategory(request(event, "New", CategorySections.section("A", 3, null)))
                .getSeatCategoryId();
        UUID byTheImageBefore = UUID.randomUUID();
        jdbc.update("INSERT INTO seat_categories (id, event_id, name, price, total_seats, available_seats, deleted) "
                + "VALUES (?, ?, 'Older', 10.00, 7, 7, FALSE)", byTheImageBefore, event);
        jdbc.update("INSERT INTO seats (id, category_id, row_label, seat_number, status, version, created_at) "
                + "SELECT gen_random_uuid(), ?, 'STAND', n, 'AVAILABLE', 0, TIMESTAMP '2026-10-01 09:00:00' "
                + "FROM generate_series(1, 5) n", byTheImageBefore);
        jdbc.update("INSERT INTO seats (id, category_id, row_label, seat_number, status, version, created_at) "
                + "SELECT gen_random_uuid(), ?, 'BOX', n, 'AVAILABLE', 0, TIMESTAMP '2026-10-01 09:00:01' "
                + "FROM generate_series(1, 2) n", byTheImageBefore);

        assertThat(sections.of(List.of(byThisImage, byTheImageBefore)))
                .containsEntry(byThisImage, List.of(CategorySections.section("A", 3, null)))
                .containsEntry(byTheImageBefore, List.of(CategorySections.section("STAND", 5, null),
                        CategorySections.section("BOX", 2, null)));
        assertThat(service.getCategoriesByEvent(event)).filteredOn(c -> c.getName().equals("Older"))
                .singleElement().satisfies(c -> assertThat(c.getSections()).hasSize(2));
    }
}
