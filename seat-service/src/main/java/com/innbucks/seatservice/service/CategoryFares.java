package com.innbucks.seatservice.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A category's fare types (V13, TIC-75): Child, Concession, Disability and
 * Infant on a lap, sold on the category's own stock.
 *
 * <p>Pricing ({@link #priceOf}), the same rule booking-service charges by:
 * the ticket's price after its price tier, then the fare. A FIXED fare costs
 * the lower of its amount and that price (a child never pays more than an
 * adult); a PERCENT fare is that share of it, rounded half-up to the cent and
 * never below 0.01 when the ticket costs anything. An infant on a lap is
 * always free (owner decision, 2026-12-02).
 *
 * <p>The list is replaced as a whole, like the add-ons: each fare type at most
 * once, so a type is the key and no id is needed to keep one. booking-service
 * keeps each ticket's fare name and price as sold, so an edit never restates
 * a sale. The age limits that go with Child and Infant are the organizer's,
 * kept in event-service (TIC-75).
 */
@Component
@Slf4j
public class CategoryFares {

    static final int MAX_NAME = 40;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final SeatCategoryFareRepository repository;

    public CategoryFares(SeatCategoryFareRepository repository) {
        this.repository = repository;
    }

    /** The fares' terms, read live: what booking-service prices a ticket's fare from. */
    public List<FareDTO> terms(UUID categoryId) {
        return repository.findByCategoryIdOrderByPositionAsc(categoryId).stream()
                .map(f -> toDto(f, null))
                .toList();
    }

    /** Sets {@code fares} on each answer, with each fare's price now from the answer's current price. */
    public void attach(Collection<CreateCategoryResponseDTO> categories) {
        List<UUID> ids = categories.stream()
                .map(CreateCategoryResponseDTO::getSeatCategoryId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<UUID, List<SeatCategoryFare>> byCategory = ids.isEmpty() ? Map.of()
                : repository.findByCategoryIdInOrderByCategoryIdAscPositionAsc(ids).stream()
                        .collect(Collectors.groupingBy(SeatCategoryFare::getCategoryId, LinkedHashMap::new,
                                Collectors.toList()));
        for (CreateCategoryResponseDTO category : categories) {
            BigDecimal now = category.getCurrentPrice() != null ? category.getCurrentPrice() : category.getPrice();
            category.setFares(byCategory.getOrDefault(category.getSeatCategoryId(), List.of()).stream()
                    .map(f -> toDto(f, now))
                    .toList());
        }
    }

    public void attach(CreateCategoryResponseDTO category) {
        if (category != null) {
            attach(List.of(category));
        }
    }

    /** The stored fares as JSON, for the price history (V11); "[]" for none. */
    public String snapshot(UUID categoryId) {
        return snapshot(repository.findByCategoryIdOrderByPositionAsc(categoryId));
    }

    static String snapshot(List<SeatCategoryFare> fares) {
        List<PriceHistory.FareTerms> terms = fares.stream()
                .map(f -> new PriceHistory.FareTerms(f.getFareType().name(), f.getName(),
                        f.getPriceMode() == null ? null : f.getPriceMode().name(), f.getAmount(), f.getPercent()))
                .toList();
        try {
            return JSON.writeValueAsString(terms);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Fare snapshot could not be written", e);
        }
    }

    /**
     * Replaces the category's fares with {@code request.fares}, after checking
     * every one; a refusal changes nothing. Runs in the caller's transaction.
     */
    public void replace(SeatCategory category, FaresRequestDTO request) {
        List<FareRequestDTO> wanted = request.getFares() == null ? List.of() : request.getFares();
        Map<FareType, SeatCategoryFare> stored = new EnumMap<>(FareType.class);
        repository.findByCategoryIdOrderByPositionAsc(category.getId()).forEach(f -> stored.put(f.getFareType(), f));

        Map<FareType, SeatCategoryFare> kept = new EnumMap<>(FareType.class);
        List<SeatCategoryFare> rows = new ArrayList<>();
        for (int position = 0; position < wanted.size(); position++) {
            FareRequestDTO in = wanted.get(position);
            FareType type = fareType(in == null ? null : in.getFareType());
            if (kept.containsKey(type)) {
                throw new BadRequestException("Fare " + type.name() + " is listed twice. A ticket type offers each "
                        + "fare at most once.");
            }
            String name = in.getName() == null || in.getName().isBlank() ? type.defaultName() : in.getName().strip();
            if (name.length() > MAX_NAME || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0) {
                throw new BadRequestException("A fare's name is one line of at most 40 characters.");
            }
            PriceMode mode = null;
            BigDecimal amount = null;
            Integer percent = null;
            if (type == FareType.INFANT) {
                if (in.getPriceMode() != null || in.getAmount() != null || in.getPercent() != null) {
                    throw new BadRequestException("An infant on a lap is free: leave out priceMode, amount and "
                            + "percent.");
                }
            } else {
                mode = priceMode(in.getPriceMode(), name);
                if (mode == PriceMode.FIXED) {
                    amount = in.getAmount();
                    if (in.getPercent() != null) {
                        throw new BadRequestException("\"" + name + "\" is a fixed price: leave out percent.");
                    }
                    if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2) {
                        throw new BadRequestException("The price of \"" + name + "\" must be above 0, with at most "
                                + "2 decimals.");
                    }
                    if (category.getPrice() != null && amount.compareTo(category.getPrice()) >= 0) {
                        throw new BadRequestException("The price of \"" + name + "\" must be below this ticket "
                                + "type's price of " + category.getPrice().setScale(2, RoundingMode.HALF_UP) + ".");
                    }
                    amount = amount.setScale(2, RoundingMode.UNNECESSARY);
                } else {
                    percent = in.getPercent();
                    if (in.getAmount() != null) {
                        throw new BadRequestException("\"" + name + "\" is a percentage: leave out amount.");
                    }
                    if (percent == null || percent < 1 || percent > 99) {
                        throw new BadRequestException("The percentage of \"" + name + "\" must be 1 to 99.");
                    }
                }
            }
            SeatCategoryFare row = stored.containsKey(type) ? stored.get(type)
                    : SeatCategoryFare.builder().categoryId(category.getId()).fareType(type).build();
            row.setPosition(position);
            row.setName(name);
            row.setPriceMode(mode);
            row.setAmount(amount);
            row.setPercent(percent);
            kept.put(type, row);
            rows.add(row);
        }

        List<SeatCategoryFare> removed = stored.values().stream()
                .filter(f -> !kept.containsKey(f.getFareType())).toList();
        repository.deleteAll(removed);
        repository.flush();
        repository.saveAll(rows);
        log.info("Fares set categoryId={} eventId={} count={} removed={}",
                category.getId(), category.getEventId(), rows.size(), removed.size());
    }

    /**
     * What a ticket at this fare costs when the ticket's price after its tier
     * is {@code base}: the rule booking-service charges by (its own copy).
     */
    public static BigDecimal priceOf(SeatCategoryFare.FareType type, SeatCategoryFare.PriceMode mode,
                                     BigDecimal amount, Integer percent, BigDecimal base) {
        if (type == FareType.INFANT) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY);
        }
        if (base == null) {
            return null;
        }
        if (mode == PriceMode.FIXED) {
            return amount == null ? base : amount.min(base).setScale(2, RoundingMode.HALF_UP);
        }
        if (percent == null) {
            return base;
        }
        BigDecimal share = base.multiply(BigDecimal.valueOf(percent)).divide(BigDecimal.valueOf(100), 2,
                RoundingMode.HALF_UP);
        BigDecimal cent = new BigDecimal("0.01");
        return base.signum() > 0 && share.compareTo(cent) < 0 ? cent : share;
    }

    static FareDTO toDto(SeatCategoryFare f, BigDecimal currentPrice) {
        return FareDTO.builder()
                .id(f.getId())
                .fareType(f.getFareType().name())
                .name(f.getName())
                .priceMode(f.getPriceMode() == null ? null : f.getPriceMode().name())
                .amount(f.getAmount())
                .percent(f.getPercent())
                .currentPrice(currentPrice == null && f.getFareType() != FareType.INFANT ? null
                        : priceOf(f.getFareType(), f.getPriceMode(), f.getAmount(), f.getPercent(), currentPrice))
                .noPlace(f.getFareType() == FareType.INFANT)
                .build();
    }

    private static FareType fareType(String value) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException("Each fare needs a fareType: CHILD, CONCESSION, DISABILITY or INFANT.");
        }
        try {
            return FareType.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown fareType \"" + value.strip() + "\". Use CHILD, CONCESSION, "
                    + "DISABILITY or INFANT.");
        }
    }

    private static PriceMode priceMode(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException("\"" + name + "\" needs a priceMode: FIXED or PERCENT.");
        }
        try {
            return PriceMode.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("\"" + name + "\" needs a priceMode: FIXED or PERCENT.");
        }
    }
}
