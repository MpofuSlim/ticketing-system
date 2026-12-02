package com.innbucks.seatservice.service;

import com.innbucks.seatservice.dto.CreateCategoryResponseDTO;
import com.innbucks.seatservice.dto.FareDTO;
import com.innbucks.seatservice.dto.FareRequestDTO;
import com.innbucks.seatservice.dto.FaresRequestDTO;
import com.innbucks.seatservice.entity.SeatCategory;
import com.innbucks.seatservice.entity.SeatCategoryFare;
import com.innbucks.seatservice.entity.SeatCategoryFare.FareType;
import com.innbucks.seatservice.entity.SeatCategoryFare.PriceMode;
import com.innbucks.seatservice.exception.BadRequestException;
import com.innbucks.seatservice.repository.SeatCategoryFareRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

/** A category's fares (TIC-75): the rules of the list, and what a ticket at each fare costs. */
class CategoryFaresTest {

    private static final UUID CATEGORY = UUID.randomUUID();

    private final SeatCategoryFareRepository repo = mock(SeatCategoryFareRepository.class);
    private final CategoryFares fares = new CategoryFares(repo);

    private static SeatCategory standard(String price) {
        SeatCategory c = new SeatCategory();
        c.setId(CATEGORY);
        c.setEventId(UUID.randomUUID());
        c.setName("Standard");
        c.setPrice(new BigDecimal(price));
        c.setTotalSeats(60);
        return c;
    }

    private static FareRequestDTO fare(String type, String mode, String amount, Integer percent) {
        FareRequestDTO f = new FareRequestDTO();
        f.setFareType(type);
        f.setPriceMode(mode);
        f.setAmount(amount == null ? null : new BigDecimal(amount));
        f.setPercent(percent);
        return f;
    }

    private static FaresRequestDTO request(FareRequestDTO... list) {
        FaresRequestDTO r = new FaresRequestDTO();
        r.setFares(new ArrayList<>(List.of(list)));
        return r;
    }

    private String refusal(FaresRequestDTO request) {
        return assertThrows(BadRequestException.class, () -> fares.replace(standard("25.00"), request)).getMessage();
    }

    @SuppressWarnings("unchecked")
    private List<SeatCategoryFare> saved() {
        ArgumentCaptor<Iterable<SeatCategoryFare>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(repo).saveAll(captor.capture());
        List<SeatCategoryFare> rows = new ArrayList<>();
        captor.getValue().forEach(rows::add);
        return rows;
    }

    @Test
    void aValidList_isStoredInOrder_withDefaultNames_andAnInfantCarriesNoPrice() {
        when(repo.findByCategoryIdOrderByPositionAsc(CATEGORY)).thenReturn(List.of());

        fares.replace(standard("25.00"), request(fare("child", "percent", null, 50),
                fare("CONCESSION", "FIXED", "15", null), fare("INFANT", null, null, null)));

        List<SeatCategoryFare> rows = saved();
        assertEquals(List.of(FareType.CHILD, FareType.CONCESSION, FareType.INFANT),
                rows.stream().map(SeatCategoryFare::getFareType).toList());
        assertEquals(List.of("Child", "Concession", "Infant on a lap"),
                rows.stream().map(SeatCategoryFare::getName).toList());
        assertEquals(List.of(0, 1, 2), rows.stream().map(SeatCategoryFare::getPosition).toList());
        assertEquals(PriceMode.PERCENT, rows.get(0).getPriceMode());
        assertEquals(50, rows.get(0).getPercent());
        assertEquals(new BigDecimal("15.00"), rows.get(1).getAmount());
        assertNull(rows.get(2).getPriceMode());
        assertNull(rows.get(2).getAmount());
        assertNull(rows.get(2).getPercent());
    }

    @Test
    void everyRule_isRefusedInTheOrganizersWords() {
        when(repo.findByCategoryIdOrderByPositionAsc(CATEGORY)).thenReturn(List.of());

        assertEquals("Unknown fareType \"SENIOR\". Use CHILD, CONCESSION, DISABILITY or INFANT.",
                refusal(request(fare("SENIOR", "FIXED", "5", null))));
        assertEquals("Each fare needs a fareType: CHILD, CONCESSION, DISABILITY or INFANT.",
                refusal(request(fare(null, "FIXED", "5", null))));
        assertEquals("Fare CHILD is listed twice. A ticket type offers each fare at most once.",
                refusal(request(fare("CHILD", "PERCENT", null, 50), fare("CHILD", "FIXED", "5", null))));
        assertEquals("\"Child\" needs a priceMode: FIXED or PERCENT.",
                refusal(request(fare("CHILD", null, null, 50))));
        assertEquals("The price of \"Child\" must be below this ticket type's price of 25.00.",
                refusal(request(fare("CHILD", "FIXED", "25", null))));
        assertEquals("The price of \"Child\" must be above 0, with at most 2 decimals.",
                refusal(request(fare("CHILD", "FIXED", "0", null))));
        assertEquals("The price of \"Child\" must be above 0, with at most 2 decimals.",
                refusal(request(fare("CHILD", "FIXED", "1.005", null))));
        assertEquals("The percentage of \"Child\" must be 1 to 99.",
                refusal(request(fare("CHILD", "PERCENT", null, 100))));
        assertEquals("The percentage of \"Child\" must be 1 to 99.",
                refusal(request(fare("CHILD", "PERCENT", null, 0))));
        assertEquals("\"Child\" is a fixed price: leave out percent.",
                refusal(request(fare("CHILD", "FIXED", "5", 50))));
        assertEquals("\"Child\" is a percentage: leave out amount.",
                refusal(request(fare("CHILD", "PERCENT", "5", 50))));
        assertEquals("An infant on a lap is free: leave out priceMode, amount and percent.",
                refusal(request(fare("INFANT", "FIXED", "1", null))));
        verify(repo, never()).saveAll(anyCollection());
    }

    @Test
    void aStoredType_isUpdatedInPlace_andATypeLeftOutIsRemoved() {
        UUID childId = UUID.randomUUID();
        SeatCategoryFare child = SeatCategoryFare.builder().id(childId).categoryId(CATEGORY)
                .fareType(FareType.CHILD).name("Child").priceMode(PriceMode.PERCENT).percent(50).build();
        SeatCategoryFare infant = SeatCategoryFare.builder().id(UUID.randomUUID()).categoryId(CATEGORY)
                .fareType(FareType.INFANT).name("Infant on a lap").build();
        when(repo.findByCategoryIdOrderByPositionAsc(CATEGORY)).thenReturn(List.of(child, infant));

        fares.replace(standard("25.00"), request(fare("CHILD", "FIXED", "10", null)));

        verify(repo).deleteAll(List.of(infant));
        List<SeatCategoryFare> rows = saved();
        assertEquals(1, rows.size());
        assertSame(child, rows.get(0));
        assertEquals(childId, rows.get(0).getId());
        assertEquals(PriceMode.FIXED, rows.get(0).getPriceMode());
        assertNull(rows.get(0).getPercent());
    }

    @Test
    void thePrice_isTheTierPriceThenTheFare_neverMoreThanAnAdult_andAnInfantIsFree() {
        BigDecimal tier = new BigDecimal("20.00");
        assertEquals(new BigDecimal("10.00"), CategoryFares.priceOf(FareType.CHILD, PriceMode.PERCENT, null, 50, tier));
        assertEquals(new BigDecimal("15.00"),
                CategoryFares.priceOf(FareType.CONCESSION, PriceMode.FIXED, new BigDecimal("15.00"), null, tier));
        assertEquals(new BigDecimal("12.00"),
                CategoryFares.priceOf(FareType.CONCESSION, PriceMode.FIXED, new BigDecimal("15.00"), null,
                        new BigDecimal("12.00")), "a fixed fare never costs more than the price on sale");
        assertEquals(new BigDecimal("0.33"),
                CategoryFares.priceOf(FareType.CHILD, PriceMode.PERCENT, null, 33, BigDecimal.ONE),
                "rounded half-up to the cent");
        assertEquals(new BigDecimal("0.01"),
                CategoryFares.priceOf(FareType.CHILD, PriceMode.PERCENT, null, 1, new BigDecimal("0.10")),
                "a paid fare never rounds to nothing");
        assertEquals(new BigDecimal("0.00"), CategoryFares.priceOf(FareType.INFANT, null, null, null, tier));
    }

    @Test
    void theListing_showsEachFaresPriceNow_fromTheCurrentPrice() {
        UUID other = UUID.randomUUID();
        when(repo.findByCategoryIdInOrderByCategoryIdAscPositionAsc(anyCollection())).thenReturn(List.of(
                SeatCategoryFare.builder().id(UUID.randomUUID()).categoryId(CATEGORY).fareType(FareType.CHILD)
                        .name("Child").priceMode(PriceMode.PERCENT).percent(50).build(),
                SeatCategoryFare.builder().id(UUID.randomUUID()).categoryId(CATEGORY).fareType(FareType.INFANT)
                        .name("Infant on a lap").build()));
        CreateCategoryResponseDTO withTier = CreateCategoryResponseDTO.builder().seatCategoryId(CATEGORY)
                .price(new BigDecimal("25.00")).currentPrice(new BigDecimal("20.00")).build();
        CreateCategoryResponseDTO none = CreateCategoryResponseDTO.builder().seatCategoryId(other)
                .price(new BigDecimal("30.00")).build();

        fares.attach(List.of(withTier, none));

        List<FareDTO> shown = withTier.getFares();
        assertEquals(new BigDecimal("10.00"), shown.get(0).getCurrentPrice());
        assertFalse(shown.get(0).isNoPlace());
        assertEquals(new BigDecimal("0.00"), shown.get(1).getCurrentPrice());
        assertTrue(shown.get(1).isNoPlace());
        assertEquals(List.of(), none.getFares());
    }

    @Test
    void theSnapshot_namesEveryTerm() {
        String json = CategoryFares.snapshot(List.of(SeatCategoryFare.builder().fareType(FareType.CHILD)
                .name("Child").priceMode(PriceMode.FIXED).amount(new BigDecimal("10.00")).build()));
        assertEquals("[{\"fareType\":\"CHILD\",\"name\":\"Child\",\"priceMode\":\"FIXED\",\"amount\":10.00,"
                + "\"percent\":null}]", json);
        assertEquals("[]", CategoryFares.snapshot(List.<SeatCategoryFare>of()));
    }
}
