package com.innbucks.seatservice.controller;

import com.innbucks.seatservice.entity.Seat;
import com.innbucks.seatservice.repository.SeatRepository;
import com.innbucks.seatservice.service.SeatService;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * TIC-183: the two public seat lists answer one bounded page, never a whole
 * category. A category may hold 500,000 seats, and loading them all for every
 * anonymous call could run seat-service out of memory, after which nobody can
 * book (booking-service reads a category's price from here).
 */
class SeatListBoundsTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();
    private final UUID category = UUID.randomUUID();

    @Test
    void theSeatList_asksTheDatabaseForOnePageInAStableOrder() {
        SeatRepository repo = mock(SeatRepository.class);
        when(repo.findByCategoryId(eq(category), any(Pageable.class))).thenReturn(List.of());
        when(repo.existsByCategoryId(category)).thenReturn(true);
        SeatService service = new SeatService(repo, null, null, null);

        service.getSeatsByCategory(category, 3, 250);

        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(repo).findByCategoryId(eq(category), page.capture());
        assertThat(page.getValue().getPageNumber()).isEqualTo(3);
        assertThat(page.getValue().getPageSize()).isEqualTo(250);
        assertThat(page.getValue().getSort()).isEqualTo(Sort.by("sectionLabel", "seatNumber", "id"));
        verify(repo).existsByCategoryId(category);
        verifyNoMoreInteractions(repo);
    }

    @Test
    void theAvailableList_withoutALimit_asksForOnePage_neverTheWholePool() {
        SeatRepository repo = mock(SeatRepository.class);
        when(repo.findByCategoryIdAndStatus(eq(category), eq(Seat.SeatStatus.AVAILABLE), any(Pageable.class)))
                .thenReturn(List.of());
        when(repo.existsByCategoryId(category)).thenReturn(true);
        SeatService service = new SeatService(repo, null, null, null);

        service.getAvailableSeatsPage(category, 0, 1000);

        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(repo).findByCategoryIdAndStatus(eq(category), eq(Seat.SeatStatus.AVAILABLE), page.capture());
        assertThat(page.getValue().getPageSize()).isEqualTo(1000);
        verify(repo).existsByCategoryId(category);
        verifyNoMoreInteractions(repo);
    }

    @Test
    void aPageLargerThan1000_orDeeperThan499_isRefused() throws Exception {
        Method list = SeatController.class.getMethod("getSeatsByCategory", UUID.class, int.class, int.class);
        Method available = SeatController.class.getMethod("getAvailableSeats",
                UUID.class, Integer.class, int.class, int.class);
        SeatController controller = new SeatController(mock(SeatService.class));

        assertThat(violations(controller, list, category, 0, 1000)).isEmpty();
        assertThat(violations(controller, list, category, 499, 1)).isEmpty();
        assertThat(violations(controller, list, category, 0, 1001)).hasSize(1);
        assertThat(violations(controller, list, category, 0, 0)).hasSize(1);
        assertThat(violations(controller, list, category, 500, 10)).hasSize(1);
        assertThat(violations(controller, list, category, -1, 10)).hasSize(1);
        assertThat(violations(controller, available, category, null, 0, 1001)).hasSize(1);
        assertThat(violations(controller, available, category, 1001, 0, 10)).hasSize(1);
        assertThat(violations(controller, available, category, null, 0, 1000)).isEmpty();
    }

    private static Set<ConstraintViolation<SeatController>> violations(SeatController c, Method m, Object... args) {
        return VALIDATOR.forExecutables().validateParameters(c, m, args);
    }
}
