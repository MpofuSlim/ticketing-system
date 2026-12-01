package com.innbucks.bookingservice.seating;

import com.innbucks.bookingservice.dto.ApiResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;

/**
 * seat-service's question about ticket types a seating plan sells (TIC-38),
 * internal only: the X-Internal-Token here, the {@code /bookings/internal/**}
 * permitAll in SecurityConfig, and the gateway's booking-internal-deny. Not
 * behind the seating switch: an existing plan's counts must keep showing.
 */
@RestController
public class SeatingCategoryInternalController {

    static final int MAX_IDS = 1000;

    private final SeatingPlanService service;
    private final String expectedInternalToken;

    public SeatingCategoryInternalController(SeatingPlanService service,
                                             @Value("${innbucks.internal-api-token:}") String expectedInternalToken) {
        this.service = service;
        this.expectedInternalToken = expectedInternalToken;
    }

    @GetMapping("/bookings/internal/categories/seating")
    @SecurityRequirements()
    @Operation(summary = "Seating plan places per ticket type (internal)",
            description = "seat-service asks so a ticket type sold on a seating plan shows the plan's places "
                    + "(`places`) and what is left (`places - taken`). `taken` counts seats and units held, sold "
                    + "or kept off sale, and count places sold or held. A ticket type no plan sells is absent. "
                    + "At most " + MAX_IDS + " ids; more is a 400.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", content = @Content(examples = @ExampleObject(value = """
                    {"code":"200 OK","message":"Seating plan places per ticket type",
                     "data":[{"categoryId":"2b3c4d5e-6f70-4812-9a3b-4c5d6e7f8091","places":300,"taken":42},
                             {"categoryId":"7d8e9f0a-1b2c-4d3e-8f4a-5b6c7d8e9f0a","places":13,"taken":13}]}"""))),
            @ApiResponse(responseCode = "400", content = @Content(examples = @ExampleObject(value = """
                    {"code":"400 BAD_REQUEST","message":"Ask about at most 1000 ticket types at a time.","data":null}"""))),
            @ApiResponse(responseCode = "401", content = @Content(examples = @ExampleObject(value = """
                    {"code":"401 UNAUTHORIZED","message":"Missing or invalid X-Internal-Token","data":null}""")))
    })
    public ResponseEntity<ApiResult<List<SeatingPlanDtos.CategorySeating>>> seating(
            @RequestParam(value = "categoryIds", required = false) List<UUID> categoryIds,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        if (!authorizedInternal(internalToken)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Missing or invalid X-Internal-Token"));
        }
        if (categoryIds != null && categoryIds.size() > MAX_IDS) {
            return ResponseEntity.badRequest().body(ApiResult.error(HttpStatus.BAD_REQUEST,
                    "Ask about at most " + MAX_IDS + " ticket types at a time."));
        }
        return ResponseEntity.ok(ApiResult.ok("Seating plan places per ticket type",
                service.seatingByCategory(categoryIds)));
    }

    private boolean authorizedInternal(String presented) {
        if (expectedInternalToken == null || expectedInternalToken.isBlank() || presented == null) {
            return false;
        }
        return MessageDigest.isEqual(expectedInternalToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}
