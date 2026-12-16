package com.innbucks.seatservice.service;

import com.innbucks.seatservice.testsupport.PostgresIntegrationTestBase;
import com.innbucks.seatservice.client.BookingServiceClient;
import com.innbucks.seatservice.client.EventServiceClient;
import com.innbucks.seatservice.dto.CopiedLayoutDTO;
import com.innbucks.seatservice.dto.CreateCategoryResponseDTO;
import com.innbucks.seatservice.dto.PriceChangeDTO;
import com.innbucks.seatservice.dto.ZwgPriceRequestDTO;
import com.innbucks.seatservice.entity.SeatCategory;
import com.innbucks.seatservice.exception.BadRequestException;
import com.innbucks.seatservice.repository.SeatCategoryRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
 * TIC-180 on real Postgres: a ticket type's own ZWG price is set and removed
 * through its own endpoint, reaches the listing and booking-service's capacity
 * read, goes on the price history as ZWG_PRICE_CHANGED, is copied onto a series
 * date, and the database refuses a price of zero or less.
 */
class ZwgPricePostgresIT extends PostgresIntegrationTestBase {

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
                .eventId(eventId).name("General").price(new BigDecimal("10.00"))
                .totalSeats(50).availableSeats(50).deleted(false).build()).getId());
    }

    private CreateCategoryResponseDTO set(UUID categoryId, String zwg) {
        return categoryService.setZwgPrice(categoryId,
                new ZwgPriceRequestDTO(zwg == null ? null : new BigDecimal(zwg)), null, "admin@example.com", true, null);
    }

    private List<PriceChangeDTO> zwgChanges(UUID categoryId) {
        return categoryService.getPriceHistory(categoryId, null, "admin@example.com", true, null).stream()
                .filter(c -> "ZWG_PRICE_CHANGED".equals(c.getChangeType())).toList();
    }

    @Test
    void setChangeAndRemove_reachTheListingTheCapacityReadAndTheHistory() {
        UUID categoryId = seedCategory();

        assertThat(set(categoryId, "300").getZwgPrice()).isEqualByComparingTo("300.00");
        assertThat(categoryService.getCategoriesByEvent(eventId).get(0).getZwgPrice()).isEqualByComparingTo("300.00");
        assertThat(categoryService.getCategoryCapacity(categoryId).getZwgPrice()).isEqualByComparingTo("300.00");

        set(categoryId, "300.00");
        assertThat(zwgChanges(categoryId)).as("the same amount again records nothing").hasSize(1);

        set(categoryId, "320.50");
        set(categoryId, null);
        assertThat(categoryService.getCategoryCapacity(categoryId).getZwgPrice()).isNull();
        assertThat(categoryService.getCategoriesByEvent(eventId).get(0).getZwgPrice()).isNull();

        List<PriceChangeDTO> changes = zwgChanges(categoryId);
        assertThat(changes).hasSize(3);
        PriceChangeDTO removed = changes.get(0);
        assertThat(removed.getOldPrice()).isEqualByComparingTo("320.50");
        assertThat(removed.getNewPrice()).isNull();
        assertThat(categoryRepository.findById(categoryId).orElseThrow().getPrice())
                .as("the USD price never moves").isEqualByComparingTo("10.00");
    }

    @Test
    void aBadPrice_isRefused_andChangesNothing() {
        UUID categoryId = seedCategory();
        set(categoryId, "300");
        assertThatThrownBy(() -> set(categoryId, "0")).isInstanceOf(BadRequestException.class)
                .hasMessage("The ZWG price must be greater than 0.");
        assertThatThrownBy(() -> set(categoryId, "12.345")).isInstanceOf(BadRequestException.class)
                .hasMessage("The ZWG price can have at most 2 decimals.");
        assertThat(categoryService.getCategoryCapacity(categoryId).getZwgPrice()).isEqualByComparingTo("300.00");
    }

    @Test
    void aSeriesDate_getsTheTemplatesZwgPrice() {
        UUID categoryId = seedCategory();
        set(categoryId, "300");
        CopiedLayoutDTO copied = copyService.copy(eventId, dateId, null);
        UUID dateCategory = copied.getCategories().get(0).getCategoryId();
        assertThat(categoryRepository.findById(dateCategory).orElseThrow().getZwgPrice())
                .isEqualByComparingTo("300.00");
    }

    @Test
    void theDatabaseRefusesAZwgPriceOfZero() {
        UUID categoryId = seedCategory();
        assertThatThrownBy(() -> jdbc.update("UPDATE seat_categories SET zwg_price = 0 WHERE id = ?", categoryId))
                .hasMessageContaining("chk_seat_categories_zwg_price");
    }
}
