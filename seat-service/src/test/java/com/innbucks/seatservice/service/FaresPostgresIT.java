package com.innbucks.seatservice.service;

import com.innbucks.seatservice.client.BookingServiceClient;
import com.innbucks.seatservice.client.EventServiceClient;
import com.innbucks.seatservice.dto.CategoryCapacityDTO;
import com.innbucks.seatservice.dto.CopiedLayoutDTO;
import com.innbucks.seatservice.dto.CreateCategoryResponseDTO;
import com.innbucks.seatservice.dto.FareDTO;
import com.innbucks.seatservice.dto.FareRequestDTO;
import com.innbucks.seatservice.dto.FaresRequestDTO;
import com.innbucks.seatservice.dto.PriceChangeDTO;
import com.innbucks.seatservice.entity.SeatCategory;
import com.innbucks.seatservice.exception.BadRequestException;
import com.innbucks.seatservice.repository.SeatCategoryRepository;
import com.innbucks.seatservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

/**
 * TIC-75 on real Postgres: fares replace as a list keyed by type, reach the
 * listing (priced now) and booking-service's capacity read (terms only), go on
 * the price history as FARES_CHANGED, are copied onto a series date, and the
 * database refuses a fare whose price does not fit its type.
 */
class FaresPostgresIT extends PostgresIntegrationTestBase {

    @MockitoBean private BookingServiceClient bookingServiceClient;
    @MockitoBean private EventServiceClient eventServiceClient;
    @Autowired private SeatCategoryService categoryService;
    @Autowired private SeatLayoutCopyService copyService;
    @Autowired private SeatCategoryRepository categoryRepository;
    @Autowired private PlatformTransactionManager txManager;
    @Autowired private JdbcTemplate jdbc;

    private TransactionTemplate tx;
    private final UUID eventId = UUID.randomUUID();
    private final UUID dateId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(txManager);
        clean();
        when(bookingServiceClient.fetchActiveCountsByCategories(anyCollection())).thenReturn(Optional.of(Map.of()));
        when(bookingServiceClient.fetchTierSoldCounts(anyCollection())).thenReturn(Optional.of(Map.of()));
        when(bookingServiceClient.fetchAddOnSoldCounts(anyCollection())).thenReturn(Optional.of(Map.of()));
    }

    @AfterEach
    void tearDown() {
        clean();
    }

    private void clean() {
        jdbc.update("DELETE FROM seat_category_fares");
        jdbc.update("DELETE FROM seat_category_add_ons");
        jdbc.update("DELETE FROM seat_category_price_tiers");
        jdbc.update("DELETE FROM seats");
        jdbc.update("DELETE FROM seat_categories");
    }

    private UUID seedCategory() {
        return tx.execute(s -> categoryRepository.save(SeatCategory.builder()
                .eventId(eventId).name("Standard").price(new BigDecimal("25.00"))
                .totalSeats(60).availableSeats(60).deleted(false).build()).getId());
    }

    private static FareRequestDTO fare(String type, String mode, String amount, Integer percent) {
        FareRequestDTO f = new FareRequestDTO();
        f.setFareType(type);
        f.setPriceMode(mode);
        f.setAmount(amount == null ? null : new BigDecimal(amount));
        f.setPercent(percent);
        return f;
    }

    private CreateCategoryResponseDTO set(UUID categoryId, FareRequestDTO... fares) {
        FaresRequestDTO request = new FaresRequestDTO();
        request.setFares(List.of(fares));
        return categoryService.setFares(categoryId, request, null, "admin@example.com", true, null);
    }

    @Test
    void aReplacement_keepsATypesRow_dropsTheLeftOut_andTheListingCapacityAndHistoryCarryIt() {
        UUID categoryId = seedCategory();
        CreateCategoryResponseDTO first = set(categoryId, fare("CHILD", "PERCENT", null, 50),
                fare("INFANT", null, null, null));
        UUID child = first.getFares().get(0).getId();
        assertThat(first.getFares()).extracting(FareDTO::getCurrentPrice)
                .containsExactly(new BigDecimal("12.50"), new BigDecimal("0.00"));

        CreateCategoryResponseDTO second = set(categoryId, fare("CONCESSION", "FIXED", "15.00", null),
                fare("CHILD", "FIXED", "10.00", null));
        assertThat(second.getFares()).extracting(FareDTO::getFareType).containsExactly("CONCESSION", "CHILD");
        assertThat(second.getFares().get(1).getId()).as("the CHILD row is kept").isEqualTo(child);

        CreateCategoryResponseDTO listed = categoryService.getCategoriesByEvent(eventId).get(0);
        assertThat(listed.getFares()).extracting(FareDTO::getName).containsExactly("Concession", "Child");
        assertThat(listed.getFares().get(0).getCurrentPrice()).isEqualByComparingTo("15.00");

        CategoryCapacityDTO capacity = categoryService.getCategoryCapacity(categoryId);
        assertThat(capacity.getFares()).extracting(FareDTO::getFareType).containsExactly("CONCESSION", "CHILD");
        assertThat(capacity.getFares().get(1).getAmount()).isEqualByComparingTo("10.00");

        List<PriceChangeDTO> history = categoryService.getPriceHistory(categoryId, null, "admin@example.com", true,
                null);
        assertThat(history).filteredOn(c -> "FARES_CHANGED".equals(c.getChangeType())).hasSize(2);
        PriceChangeDTO latest = history.stream().filter(c -> "FARES_CHANGED".equals(c.getChangeType()))
                .findFirst().orElseThrow();
        assertThat(latest.getFaresBefore()).extracting(PriceChangeDTO.Fare::getFareType)
                .containsExactly("CHILD", "INFANT");
        assertThat(latest.getFaresAfter()).extracting(PriceChangeDTO.Fare::getFareType)
                .containsExactly("CONCESSION", "CHILD");
        assertThat(latest.getTiersBefore()).isNull();

        set(categoryId, fare("CONCESSION", "FIXED", "15.00", null), fare("CHILD", "FIXED", "10.00", null));
        assertThat(categoryService.getPriceHistory(categoryId, null, "admin@example.com", true, null))
                .as("an unchanged list records nothing")
                .filteredOn(c -> "FARES_CHANGED".equals(c.getChangeType())).hasSize(2);
    }

    @Test
    void aRefusedList_changesNothing() {
        UUID categoryId = seedCategory();
        set(categoryId, fare("CHILD", "PERCENT", null, 50));

        assertThatThrownBy(() -> set(categoryId, fare("CHILD", "FIXED", "30.00", null)))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("The price of \"Child\" must be below this ticket type's price of 25.00.");
        assertThat(jdbc.queryForObject("SELECT percent FROM seat_category_fares", Integer.class)).isEqualTo(50);
    }

    @Test
    void aSeriesDate_getsTheTemplatesFares() {
        UUID categoryId = seedCategory();
        set(categoryId, fare("CHILD", "PERCENT", null, 50), fare("INFANT", null, null, null));

        CopiedLayoutDTO copied = copyService.copy(eventId, dateId, null);

        UUID dateCategory = copied.getCategories().get(0).getCategoryId();
        assertThat(jdbc.queryForList("SELECT fare_type FROM seat_category_fares WHERE category_id = ? "
                + "ORDER BY position", String.class, dateCategory)).containsExactly("CHILD", "INFANT");
    }

    @Test
    void theDatabaseRefusesAFareWhosePriceDoesNotFitItsType_andOneTypeTwice() {
        UUID categoryId = seedCategory();
        String insert = "INSERT INTO seat_category_fares (id, category_id, position, fare_type, name, price_mode, "
                + "amount, percent, created_at) VALUES (gen_random_uuid(), ?, 0, ?, 'x', ?, ?, ?, now())";
        assertThatThrownBy(() -> jdbc.update(insert, categoryId, "INFANT", "FIXED", new BigDecimal("1"), null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, categoryId, "CHILD", "PERCENT", null, 100))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, categoryId, "CHILD", null, null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, categoryId, "SENIOR", "FIXED", new BigDecimal("1"), null))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update(insert, categoryId, "CHILD", "PERCENT", null, 50);
        assertThatThrownBy(() -> jdbc.update(insert, categoryId, "CHILD", "PERCENT", null, 40))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
