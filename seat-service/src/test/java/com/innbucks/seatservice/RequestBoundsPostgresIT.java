package com.innbucks.seatservice;

import com.innbucks.seatservice.client.BookingServiceClient;
import com.innbucks.seatservice.client.EventServiceClient;
import com.innbucks.seatservice.config.RequestNumberBounds;
import com.innbucks.seatservice.entity.SeatCategory;
import com.innbucks.seatservice.repository.SeatCategoryRepository;
import com.innbucks.seatservice.security.JwtUtil;
import com.innbucks.seatservice.testsupport.PostgresIntegrationTestBase;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What a caller got wrong is a 400 that says so, through the real HTTP layer and
 * Postgres: a number outside the bound (refused as it is read, on every price), a
 * malformed id, a body that isn't JSON, a value its column can't hold.
 */
@AutoConfigureMockMvc
class RequestBoundsPostgresIT extends PostgresIntegrationTestBase {

    private static final List<String> TOO_LONG = List.of("1e20000000", "1e-20000000");

    @MockitoBean private BookingServiceClient bookingServiceClient;
    @MockitoBean private EventServiceClient eventServiceClient;

    @Autowired private MockMvc mvc;
    @Autowired private SeatCategoryRepository categoryRepository;
    @Autowired private JdbcTemplate jdbc;

    @Value("${jwt.secret}")
    private String jwtSecret;
    @Value("${innbucks.internal-api-token}")
    private String internalToken;

    private UUID eventId;
    private String category;

    @BeforeEach
    void setUp() {
        clean();
        when(bookingServiceClient.fetchActiveCountsByCategories(any())).thenReturn(Optional.of(Map.of()));
        eventId = UUID.randomUUID();
        category = "/seat-categories/" + categoryRepository.save(SeatCategory.builder()
                .eventId(eventId).name("General").price(new BigDecimal("10.00"))
                .totalSeats(50).availableSeats(50).deleted(false).build()).getId();
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM seat_category_fares");
        jdbc.update("DELETE FROM seat_category_add_ons");
        jdbc.update("DELETE FROM seat_category_price_tiers");
        jdbc.update("DELETE FROM seats");
        jdbc.update("DELETE FROM seat_categories");
    }

    @Test
    void aNumberOutsideTheBound_isRefusedAtOnce_onEveryPrice() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            for (String n : TOO_LONG) {
                refused(HttpMethod.POST, "/seat-categories", """
                        {"eventId":"%s","name":"VIP","price":%s,"priceTiers":[{"name":"Early bird","price":5,"quantity":5}],
                         "sections":[{"section":"A","seatCount":5}]}""".formatted(eventId, n), "price");
                refused(HttpMethod.PUT, category, "{\"name\":\"General\",\"price\":" + n + "}", "price");
                refused(HttpMethod.PUT, category + "/price-tiers",
                        "{\"tiers\":[{\"name\":\"Early bird\",\"price\":" + n + ",\"quantity\":5}]}",
                        "tiers[0].price");
                refused(HttpMethod.PUT, category + "/add-ons",
                        "{\"addOns\":[{\"name\":\"Parking\",\"price\":5},{\"name\":\"Meal\",\"price\":" + n + "}]}",
                        "addOns[1].price");
                refused(HttpMethod.PUT, category + "/fares",
                        "{\"fares\":[{\"fareType\":\"CHILD\",\"name\":\"Child\",\"priceMode\":\"FIXED\",\"amount\":" + n + "}]}",
                        "fares[0].amount");
                refused(HttpMethod.PUT, category + "/zwg-price", "{\"zwgPrice\":" + n + "}", "zwgPrice");
                refused(HttpMethod.POST, "/seat-categories/internal/price-by-name",
                        "{\"eventIds\":[\"" + eventId + "\"],\"categoryName\":\"General\",\"price\":" + n + "}", "price");
            }
        });
    }

    private void refused(HttpMethod method, String path, String body, String field) throws Exception {
        send(method, path, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data['" + field + "']").value(RequestNumberBounds.MESSAGE));
    }

    @Test
    void anOrdinaryPrice_isUnchanged_andOneItsColumnCantHold_isA400() throws Exception {
        send(HttpMethod.PUT, category, "{\"name\":\"General\",\"price\":12.345}").andExpect(status().isOk());

        String tooLong = "Something in this request is too long or too large to save. Shorten the text or check the "
                + "amounts, then try again.";
        send(HttpMethod.PUT, category, "{\"name\":\"General\",\"price\":100000000}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(tooLong));
        send(HttpMethod.PUT, category, "{\"name\":\"General\",\"price\":10,\"description\":\"" + "x".repeat(300) + "\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(tooLong));
        // Already refused in its own words, and still is.
        send(HttpMethod.PUT, category + "/zwg-price", "{\"zwgPrice\":100000000}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("The ZWG price is too large."));
    }

    @Test
    void aMalformedId_onAPublicRead_is400_namingTheParameter() throws Exception {
        for (String path : List.of("/seat-categories/x", "/seats/x/lookup")) {
            mvc.perform(get(path)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Validation failed"))
                    .andExpect(jsonPath("$.data.id").value("Must be a valid UUID."));
        }
        mvc.perform(get("/seat-categories").param("eventId", "x")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.eventId").value("Must be a valid UUID."));
        mvc.perform(get("/seats").param("categoryId", "x")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.categoryId").value("Must be a valid UUID."));
        mvc.perform(get("/seat-categories/by-events").param("eventIds", "x")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.eventIds").value("Invalid value."));
    }

    @Test
    void aBodyThatCantBeRead_is400_sayingWhere() throws Exception {
        send(HttpMethod.PUT, category, "{\"name\":").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.body").value("The request body is not valid JSON."));
        send(HttpMethod.PUT, category, "[]").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.body").value("The request body must be a single JSON object."));
        send(HttpMethod.PUT, category, "").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.body").value("A request body is required."));
        send(HttpMethod.PUT, category, "{\"name\":\"General\",\"price\":\"ten\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.price").value("Must be a number."));
        send(HttpMethod.PUT, category + "/add-ons", "{\"addOns\":[{\"id\":\"p-1\",\"name\":\"Parking\",\"price\":5}]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data['addOns[0].id']").value("Must be a valid UUID."));
    }

    private ResultActions send(HttpMethod method, String path, String body) throws Exception {
        return mvc.perform(request(method, path).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Internal-Token", internalToken)
                .header("Authorization", "Bearer " + Jwts.builder()
                        .subject("admin@example.com")
                        .issuer(JwtUtil.TOKEN_ISSUER)
                        .audience().add(JwtUtil.TOKEN_AUDIENCE).and()
                        .claim("roles", List.of("SUPER_ADMIN"))
                        .issuedAt(new Date())
                        .expiration(Date.from(Instant.now().plusSeconds(600)))
                        .signWith(Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8)))
                        .compact()));
    }
}
