package com.innbucks.userservice.controller;

import com.innbucks.userservice.dto.ApiResult;
import com.innbucks.userservice.service.SupportPortalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The bank's support portal signs an agent in (FC-61). Server to server only:
 * the portal's key never goes to a browser.
 */
@RestController
@RequestMapping("/auth/support-portal")
@RequiredArgsConstructor
@Tag(name = "Support portal", description = "Sign-in for the bank's customer support portal")
public class SupportPortalController {

    private final SupportPortalService supportPortal;

    @Schema(description = "The agent note the portal signs for the agent at the screen.")
    public record TokenRequest(
            @Schema(description = "Required. A compact RS256 JWT signed with the portal's private key: "
                    + "iss, aud=innbucks-support, sub (the agent's id in the bank's system, a-z 0-9 . _ -, "
                    + "up to 64), jti (unique per note), iat, exp (at most 60 seconds after iat), name, "
                    + "role (AGENT or SUPERVISOR); optional fraudDesk (boolean), email and phone (the "
                    + "agent's own). iat may be at most 30 seconds ahead of our clock. A phone that is not a "
                    + "valid mobile number refuses the note. Without a phone the agent can search and view, "
                    + "but every support action answers 403 agent_phone_required: the rule that stops an agent "
                    + "acting on their own account needs their number. Markup in name is removed.",
                    example = "eyJhbGciOiJSUzI1NiJ9.eyJpc3MiOiJiYW5rLXN1cHBvcnQtcG9ydGFsIiwiYXVkIjoiaW5uYnVja3Mtc3VwcG9ydCIsInN1YiI6ImFnLTEwNDIifQ.c2lnbmF0dXJl")
            String assertion) {}

    @PostMapping("/token")
    @SecurityRequirements({})
    @Operation(summary = "Swap the portal key and a signed agent note for an agent's access token",
            description = """
                    Server to server only. Send the portal key in `X-Api-Key`, from an address InnBucks has \
                    allow-listed, and a fresh note the portal signed for the agent at the screen. The answer is \
                    a 15-minute bearer token FOR THAT AGENT, carrying the support permissions of their role: \
                    every support endpoint (InnBucks app and Foundry accounts, InnRewards, Marketplace) works \
                    with it unchanged, and every search, view and action is recorded under the agent's name.

                    The first exchange for an agent creates their InnBucks support account; later ones keep its \
                    name, contact details and role up to date. A note is used once. There is no refresh token: \
                    ask for a new token shortly before `expiresIn` runs out.

                    A wrong key, an address outside the list, a bad, expired, post-dated or replayed note, and an \
                    agent InnBucks has switched off are all the same `401 support_portal_rejected`. Every call that \
                    gets past the key and the address counts against the portal's daily limit, a refused note \
                    included.

                    The agent's InnBucks account signs in only here: it has no password, and forgot-password, \
                    reset-password and the password login refuse it.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Token issued",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "200 OK",
                              "message": "Support portal token issued",
                              "data": {
                                "token": "eyJhbGciOiJIUzI1NiJ9…",
                                "tokenType": "Bearer",
                                "expiresIn": 900,
                                "agent": {
                                  "agentId": "ag-1042",
                                  "name": "Tariro Moyo",
                                  "roles": ["CALL_CENTER_AGENT"],
                                  "permissions": ["customer-messages:send", "device-security:manage", "device-security:read", "loyalty-support:manage", "loyalty-support:read", "marketplace-support:manage", "marketplace-support:read", "support-console:manage", "support-console:read"]
                                }
                              }
                            }"""))),
            @ApiResponse(responseCode = "401", description = "Key, address or note refused",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "401 UNAUTHORIZED", "message": "Support portal sign-in rejected.", "data": { "errorCode": "support_portal_rejected" } }"""))),
            @ApiResponse(responseCode = "404", description = "Support portal sign-in is switched off on this server",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "404 NOT_FOUND", "message": "Not found.", "data": { "errorCode": "not_found" } }"""))),
            @ApiResponse(responseCode = "429", description = "The portal's daily sign-in limit is reached",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "429 TOO_MANY_REQUESTS", "message": "The support portal has reached today's sign-in limit. Contact InnBucks.", "data": { "errorCode": "support_portal_daily_limit" } }"""))),
            @ApiResponse(responseCode = "503", description = "Not set up yet, or a dependency is down",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            { "code": "503 SERVICE_UNAVAILABLE", "message": "Support portal sign-in is temporarily unavailable. Please try again.", "data": { "errorCode": "support_portal_unavailable" } }""")))
    })
    public ResponseEntity<ApiResult<SupportPortalService.TokenResponse>> token(
            @RequestHeader(value = PosTokenController.API_KEY_HEADER, required = false) String apiKey,
            @RequestBody(required = false) TokenRequest body,
            HttpServletRequest request) {
        SupportPortalService.TokenResponse token = supportPortal.exchange(apiKey,
                body == null ? null : body.assertion(), PosTokenController.clientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Support portal token issued", token));
    }
}
