package com.innbucks.bookingservice.controller;

import com.innbucks.bookingservice.dto.ApiResult;
import com.innbucks.bookingservice.zwg.CurrencyQuoteDTO;
import com.innbucks.bookingservice.zwg.CurrencyQuoteService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.UUID;

/**
 * The public currency quote (TIC-180): what an event's tickets cost in USD and,
 * when it sells in ZWG, in ZWG. No session needed (permitAll for exactly this
 * GET); rides the gateway's {@code /bookings/**} route.
 */
@RestController
@RequestMapping("/bookings/currencies")
@RequiredArgsConstructor
@Tag(name = "Bookings", description = "Ticket bookings")
public class CurrencyQuoteController {

    static final String EXAMPLE_QUOTE_ZWG = """
            {
              "code": "200 OK",
              "message": "Prices resolved",
              "data": {
                "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                "currencies": ["USD", "ZWG"],
                "zwgPricing": "OFFICIAL_RATE",
                "rate": { "ratePerUsd": 26.830000, "effectiveFrom": "2026-12-01T06:00:00Z" },
                "categories": [
                  {
                    "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                    "name": "VIP",
                    "usd": { "price": 10.00, "currentPrice": 8.00 },
                    "zwg": { "price": 268.00, "currentPrice": 215.00 },
                    "addOns": [
                      { "addOnId": "a1b2c3d4-0e1f-4a2b-8c3d-4e5f6a7b8c01", "name": "Parking pass", "usd": 5.00, "zwg": 134.00 }
                    ],
                    "fares": [
                      { "fareType": "CHILD", "name": "Child", "usd": 4.00, "zwg": 107.00 },
                      { "fareType": "INFANT", "name": "Infant on a lap", "usd": 0.00, "zwg": 0.00 }
                    ]
                  }
                ]
              }
            }
            """;

    static final String EXAMPLE_QUOTE_USD_ONLY = """
            {
              "code": "200 OK",
              "message": "Prices resolved",
              "data": {
                "eventId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                "currencies": ["USD"],
                "zwgPricing": null,
                "rate": null,
                "categories": [
                  {
                    "categoryId": "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                    "name": "VIP",
                    "usd": { "price": 10.00, "currentPrice": 8.00 },
                    "zwg": null,
                    "addOns": [],
                    "fares": []
                  }
                ]
              }
            }
            """;

    private final CurrencyQuoteService quotes;

    @GetMapping("/{eventId}")
    @Operation(summary = "An event's prices in each currency it sells in",
            description = "Public, no session. Every ticket type with its full and current price (the tier on "
                    + "sale now), its add-ons and its fares, in USD and, when the event sells in ZWG right now, "
                    + "in ZWG (TIC-180): at InnBucks' official rate (rate is set) or at the organizer's own ZWG "
                    + "price per ticket type (zwg is null on a ticket type with none). ZWG amounts are whole "
                    + "ZiG, worked out exactly as a booking is charged. Display only: a booking prices itself "
                    + "when the tickets are held. ZWG is left out (currencies [\"USD\"]) when it is not offered "
                    + "right now; that is never an error. Cache-Control: public, max-age=60.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The prices", content = @Content(
                    mediaType = "application/json", examples = {
                    @ExampleObject(name = "Sells in USD and ZWG at the official rate", value = EXAMPLE_QUOTE_ZWG),
                    @ExampleObject(name = "Sells in USD only", value = EXAMPLE_QUOTE_USD_ONLY)})),
            @ApiResponse(responseCode = "404", description = "EVENT_NOT_FOUND: a draft, rejected, deleted or "
                    + "unknown event, one answer for all four.", content = @Content(mediaType = "application/json",
                    examples = @ExampleObject(name = "Event not published or unknown",
                            value = BookingController.EXAMPLE_EVENT_NOT_FOUND))),
            @ApiResponse(responseCode = "503", description = "TRY_AGAIN: event-service could not be asked. "
                    + "Without errorCode: seat-service could not be asked.", content = @Content(
                    mediaType = "application/json", examples = {
                    @ExampleObject(name = "Could not check the event (TRY_AGAIN)",
                            value = BookingController.EXAMPLE_EVENT_UNCHECKED),
                    @ExampleObject(name = "seat-service unavailable", value = """
                            { "code": "503 SERVICE_UNAVAILABLE", "message": "We're having trouble checking seat availability right now. Please try again in a moment.", "data": null }
                            """)}))
    })
    public ResponseEntity<ApiResult<CurrencyQuoteDTO>> quote(@PathVariable UUID eventId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic())
                .body(ApiResult.ok("Prices resolved", quotes.quote(eventId)));
    }
}
