package com.innbucks.userservice.controller;

import com.innbucks.userservice.cells.CellAffinityChecker;
import com.innbucks.userservice.util.MsisdnMasking;
import com.innbucks.userservice.dto.*;
import com.innbucks.userservice.security.JwtUtil;
import com.innbucks.userservice.service.AuditContext;
import com.innbucks.userservice.service.AuditEventType;
import com.innbucks.userservice.service.AuditService;
import com.innbucks.userservice.service.AuthService;
import com.innbucks.userservice.service.CustomerService;
import com.innbucks.userservice.service.LoginRateLimiter;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.security.MfaPolicy;
import com.innbucks.userservice.security.MfaTokenService;
import com.innbucks.userservice.service.MfaService;
import com.innbucks.userservice.service.OtpService;
import com.innbucks.userservice.service.PasswordResetService;
import com.innbucks.userservice.service.TokenRevocationService;
import org.springframework.web.server.ResponseStatusException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Authentication", description = "User registration and login endpoints.")
public class AuthController {

    private final AuthService authService;
    private final CustomerService customerService;
    private final TokenRevocationService tokenRevocationService;
    private final OtpService otpService;
    private final CellAffinityChecker cellAffinityChecker;
    private final JwtUtil jwtUtil;
    private final com.innbucks.userservice.security.LoyaltySessionTokenIssuer loyaltySessionTokenIssuer;
    private final LoginRateLimiter loginRateLimiter;
    private final AuditService auditService;
    private final PasswordResetService passwordResetService;
    private final MfaService mfaService;
    private final MfaTokenService mfaTokenService;
    private final MfaPolicy mfaPolicy;
    private final UserRepository userRepository;
    private final com.innbucks.userservice.service.FederatedLoginService federatedLoginService;
    private final com.innbucks.userservice.service.BusinessRegistrationService businessRegistrationService;

    /** Counts a repeated sign-out of one token, which writes no audit row (2026-12-17). */
    private com.innbucks.userservice.service.UnauditedRefusals unauditedRefusals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setUnauditedRefusals(com.innbucks.userservice.service.UnauditedRefusals unauditedRefusals) {
        this.unauditedRefusals = unauditedRefusals;
    }

    @PostMapping("/register")
    @SecurityRequirements()
    @Operation(summary = "Register system user",
            description = "Submits a system-user account for approval. **No password is supplied here** — the " +
                    "account is created inactive and pending SUPER_ADMIN approval. On approval (the first " +
                    "activation via `PUT /admin/users/{id}/active`) the account is assigned a randomly-generated " +
                    "one-time temporary password (delivered to the user over email/SMS) and flagged to change " +
                    "it on first login. " +
                    "The caller picks one or more `defaultServices` (`ticketing`, `loyalty`, `marketplace`); the server derives " +
                    "the role and the underlying microservice access. `ticketing` -> EVENT_ORGANIZER " +
                    "(events/seats/bookings/payments). `loyalty` -> MERCHANT_ADMIN (loyalty/payments). Picking " +
                    "both grants both. When `isBusiness` is true, `businessName`, `businessAddress` and " +
                    "`bpoNumber` are required. Customers must use the tiered /auth/customer/register endpoints.\n\n" +
                    "**This is business self-sign-up only.** A non-empty `roles` list is refused (400 " +
                    "`roles_not_accepted`) — staff accounts are created with `POST /admin/staff`; an absent or " +
                    "empty `roles` is accepted. An address on an InnBucks staff domain is refused (400 " +
                    "`email_domain_reserved`), checked before the duplicate-email check.\n\n" +
                    "**A phone that already has an InnBucks app account.** When the number belongs to an account " +
                    "that is only a customer (the person signed in to the InnBucks app), or a customer who is " +
                    "also a sales agent, registering without " +
                    "`phoneCode` is 409 `phone_code_required`. Ask for a code with `POST /auth/register/phone-code`, " +
                    "then send the same registration again with `phoneCode`. The business is then ADDED to that " +
                    "account: its email, name and business details are set, and each service becomes a service " +
                    "request waiting for a SUPER_ADMIN (201 with `addedToExistingAccount: true`). The account " +
                    "stays a customer until a request is approved, and the InnBucks app keeps working. A wrong or " +
                    "expired code is 400 `phone_code_invalid`; a registration already waiting is 409 " +
                    "`business_registration_pending`. A sales agent's account that already signs in to the " +
                    "portal with another email is 409 `email_mismatch` (checked after the code, so ask for a new " +
                    "one): register with that email. Any other account on the number, or a number that is an " +
                    "InnBucks staff member's contact phone, is 400 \"Phone number already registered\".")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201",
                    description = "Registration submitted, pending approval",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = AuthResponseDTO.class),
                            examples = @ExampleObject(name = "Pending approval", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Registration submitted. Your account is pending approval by a SUPER_ADMIN.",
                                      "data": {
                                        "roles": ["EVENT_ORGANIZER"],
                                        "defaultServices": ["ticketing"],
                                        "email": "alice@innbucks.co.zw",
                                        "mfaRequired": false,
                                        "mustChangePassword": false
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Validation failed, or email / phone already registered",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Validation failed", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Validation failed",
                                      "data": {
                                        "email": "Email is required",
                                        "businessNameValid": "businessName is required for a business account"
                                      }
                                    }
                                    """),
                            @ExampleObject(name = "Already registered", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Email already registered",
                                      "data": null
                                    }
                                    """),
                            @ExampleObject(name = "A roles list was sent", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Staff accounts are created by an administrator with POST /admin/staff.",
                                      "data": { "errorCode": "roles_not_accepted", "field": "roles" }
                                    }
                                    """),
                            @ExampleObject(name = "An InnBucks staff address", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "InnBucks staff addresses can't be used here. Your administrator will invite you.",
                                      "data": { "errorCode": "email_domain_reserved", "field": "email" }
                                    }
                                    """),
                            @ExampleObject(name = "Phone already registered", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Phone number already registered",
                                      "data": null
                                    }
                                    """),
                            @ExampleObject(name = "Wrong or expired code", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "That code is wrong or has expired. Ask for a new one.",
                                      "data": { "errorCode": "phone_code_invalid" }
                                    }
                                    """)
                    })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
                    description = "The phone has an InnBucks app account: send a code first, or a registration "
                            + "on it is already waiting",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Code required", value = """
                                    {
                                      "code": "409 CONFLICT",
                                      "message": "This number already has an InnBucks app account. We can add your business to it: ask for a code, then send your registration again with the code.",
                                      "data": { "errorCode": "phone_code_required" }
                                    }
                                    """),
                            @ExampleObject(name = "Already waiting", value = """
                                    {
                                      "code": "409 CONFLICT",
                                      "message": "Your business registration is already waiting for approval.",
                                      "data": { "errorCode": "business_registration_pending" }
                                    }
                                    """),
                            @ExampleObject(name = "A sales agent's portal email differs", value = """
                                    {
                                      "code": "409 CONFLICT",
                                      "message": "This account already signs in to the Foundry portal with another email. Register with that email, with a new code.",
                                      "data": { "errorCode": "email_mismatch" }
                                    }
                                    """)
                    }))
    })
    public ResponseEntity<ApiResult<AuthResponseDTO>> register(@Valid @RequestBody RegisterRequestDTO request) {
        cellAffinityChecker.requireDomesticMsisdn(request.getPhoneNumber());
        log.info("Received registration request email={}", request.getEmail());
        AuthResponseDTO response = authService.register(request);
        if (Boolean.TRUE.equals(response.getAddedToExistingAccount())) {
            log.info("Registration added to an existing app account, pending approval email={}", request.getEmail());
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(ApiResult.created(ADDED_TO_EXISTING_ACCOUNT_MESSAGE, response));
        }
        log.info("Registration submitted, pending approval email={}", request.getEmail());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Registration submitted. Your account is pending approval by a SUPER_ADMIN.", response));
    }

    static final String ADDED_TO_EXISTING_ACCOUNT_MESSAGE = "Your business was added to your InnBucks app account "
            + "and is waiting for approval. We'll email you when it's approved.";

    /**
     * The one answer for every well-formed number (2026-12-17, bot-abuse batch
     * 5): it must not say whether a code went out, or the endpoint tells anyone
     * which numbers hold an InnBucks app account.
     */
    static final String PHONE_CODE_SENT_MESSAGE = "If this number has an InnBucks app account we can add a business "
            + "to, we've sent it a code. It expires in 5 minutes.";

    @PostMapping("/register/phone-code")
    @SecurityRequirements()
    @Operation(summary = "Send a code to add a business to an InnBucks app account",
            description = "For a registration whose phone already has an InnBucks app account (`POST /auth/register` "
                    + "answered 409 `phone_code_required`). Sends a 6-digit code to that phone by SMS (WhatsApp if "
                    + "SMS fails). Send it as `phoneCode` with the same registration to add the business to the "
                    + "account. The code lasts 5 minutes, three wrong tries void it, and a number may ask for 3 "
                    + "codes in 10 minutes (then 429 for 30 minutes) and 20 in the 24 hours from its first (then 429 "
                    + "with the wait until those 24 hours end). It is only ever good for adding a business: "
                    + "it signs nobody in.\n\n"
                    + "**The answer is the same for every phone number** (200, the message below): a code is sent "
                    + "only when the number's account is an InnBucks app customer a business can be added to, with "
                    + "no business registration already waiting, but the endpoint never says whether it sent one. "
                    + "Every request spends the number's allowance either way, so a 429 says nothing either. The "
                    + "SMS leaves after the answer: a code that does not arrive within a minute or two can be "
                    + "asked for again. Show the message as it is, then the code field; never tell the person "
                    + "the number has (or has no) account. Only a value that is not a phone number at all is 400.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Accepted. A code was sent if the number can take a business; the answer is the "
                            + "same either way",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(name = "Accepted",
                            value = """
                                    {
                                      "code": "200 OK",
                                      "message": "If this number has an InnBucks app account we can add a business to, we've sent it a code. It expires in 5 minutes.",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "The value is not a phone number",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(
                            name = "Not a phone number", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Invalid phone number: 07796",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429",
                    description = "Too many codes for this number (3 in 10 minutes, or 20 in 24 hours), or the "
                            + "cell's hourly SMS ceiling is reached: the same answer whether or not the number "
                            + "has an account",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Too many codes", value = """
                                    {
                                      "code": "429 TOO_MANY_REQUESTS",
                                      "message": "Too many OTP requests. Try again in 30 minute(s).",
                                      "data": null
                                    }
                                    """),
                            @ExampleObject(name = "Daily limit", value = """
                                    {
                                      "code": "429 TOO_MANY_REQUESTS",
                                      "message": "Too many OTP requests. Try again in 1380 minute(s).",
                                      "data": null
                                    }
                                    """)
                    }))
    })
    public ResponseEntity<ApiResult<Void>> requestRegistrationPhoneCode(
            @Valid @RequestBody com.innbucks.userservice.dto.OtpRequestDTO request) {
        cellAffinityChecker.requireDomesticMsisdn(request.getPhoneNumber());
        log.info("Business registration code requested phone={}", MsisdnMasking.mask(request.getPhoneNumber()));
        try {
            businessRegistrationService.sendCode(request.getPhoneNumber());
        } catch (OtpService.OtpRateLimitException e) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(ApiResult.error(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
        }
        return ResponseEntity.ok(ApiResult.ok(PHONE_CODE_SENT_MESSAGE, null));
    }

    @PostMapping("/login")
    @SecurityRequirements()
    @Operation(summary = "Login (customer or system user)",
            description = """
                    Authenticates a user and returns a JWT bearer token.

                    **Identifier:** supply a single `identifier` field containing either an email address or a phone
                    number, together with `password`. The server picks the matching lookup based on whether the value
                    contains an `@`.
                    - Customers registered at tier 1 typically log in with their phone number.
                    - System users (EVENT_ORGANIZER, MERCHANT_ADMIN) log in with email.

                    **Tier / verified claims:** on success the response includes the customer's `tier` (1..4) and `verified` flag.
                    These are also embedded in the JWT as claims, so every downstream service can enforce tier-based access
                    without re-querying user-service. System users get `verified=true`; `tier` is null for system accounts.

                    **Using the token:** send it on every authenticated request as `Authorization: Bearer <token>`.
                    To pick up a new tier after the customer upgrades (e.g. tier 2 → tier 3), log in again to receive
                    a fresh token — the old token keeps its original tier claim until it expires.

                    **Remembered device (skip 2FA):** if 2FA would otherwise be required but this device was
                    previously trusted, send the `X-Device-Trust-Token` header (the `deviceTrustToken` returned by
                    a prior `/auth/login/mfa` with `rememberDevice=true`) together with the same `X-Device-Id`. When
                    the token matches and hasn't expired, the 2FA challenge is skipped and a full token is returned
                    directly (no `mfaRequired`). A missing / wrong / expired trust token is harmless — the normal
                    2FA challenge is returned instead.
                    """)
            @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Login successful",
                    content = @Content(
                            mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Customer login (phone-only)", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Login successful",
                                              "data": {
                                                "token": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIrMjYzNzcxMjM0NTY3Iiwicm9sZXMiOlsiQ1VTVE9NRVIiXSwic2VydmljZXMiOltdLCJ0aWVyIjoyLCJ2ZXJpZmllZCI6ZmFsc2UsInBob25lTnVtYmVyIjoiKzI2Mzc3MTIzNDU2NyIsImZpcnN0TmFtZSI6IkphbmUiLCJsYXN0TmFtZSI6IkRvZSIsImlhdCI6MTcxNTY2NTYwMCwiZXhwIjoxNzE1NzUyMDAwfQ.access-signature",
                                                "refreshToken": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIrMjYzNzcxMjM0NTY3IiwidHlwZSI6InJlZnJlc2giLCJpYXQiOjE3MTU2NjU2MDAsImV4cCI6MTcxNjI3MDQwMH0.refresh-signature",
                                                "roles": ["CUSTOMER"],
                                                "permissions": [],
                                                "defaultServices": [],
                                                "mfaRequired": false,
                                                "tier": 2,
                                                "verified": false
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "System user login", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Login successful",
                                              "data": {
                                                "token": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJhbGljZUBpbm5idWNrcy5jby56dyIsInJvbGVzIjpbIkVWRU5UX09SR0FOSVpFUiJdLCJzZXJ2aWNlcyI6WyJldmVudC1zZXJ2aWNlIiwiYm9va2luZy1zZXJ2aWNlIiwic2VhdC1zZXJ2aWNlIiwicGF5bWVudC1zZXJ2aWNlIl0sInRpZXIiOjQsInZlcmlmaWVkIjp0cnVlLCJpYXQiOjE3MTU2NjU2MDAsImV4cCI6MTcxNTc1MjAwMH0.access-signature",
                                                "refreshToken": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJhbGljZUBpbm5idWNrcy5jby56dyIsInR5cGUiOiJyZWZyZXNoIiwiaWF0IjoxNzE1NjY1NjAwLCJleHAiOjE3MTYyNzA0MDB9.refresh-signature",
                                                "email": "alice@innbucks.co.zw",
                                                "roles": ["EVENT_ORGANIZER"],
                                                "permissions": [],
                                                "defaultServices": ["ticketing"],
                                                "mfaRequired": false,
                                                "tier": 4,
                                                "verified": true
                                              }
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid credentials or missing identifier"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "A staff account whose invite has not been redeemed. A backstop: creation, "
                            + "adoption and reactivation all leave such an account with no usable password, so the "
                            + "password step normally answers the ordinary 400 first. Send the person to their "
                            + "invite email.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Staff invite not yet redeemed", value = """
                                    {
                                      "code": "401 UNAUTHORIZED",
                                      "message": "This account hasn't been set up yet. Use the invite link we emailed you to set a password.",
                                      "data": { "errorCode": "staff_invite_pending" }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Account has been registered but not yet approved by a SUPER_ADMIN. " +
                            "Returned instead of a generic 400 so the caller knows the credentials " +
                            "aren't the problem — the account simply isn't activated yet. The " +
                            "`errorCode` is `account_pending_approval` so the FE can route to a " +
                            "\"pending approval\" screen rather than a \"wrong password\" one.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Account pending approval", value = """
                                    {
                                      "code": "403 FORBIDDEN",
                                      "message": "Your account is pending approval. You'll be able to sign in once an administrator approves it.",
                                      "data": { "errorCode": "account_pending_approval" }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "423",
                    description = "Account locked due to too many consecutive failed login attempts " +
                            "(default 7). The `lockedUntil` ISO-8601 timestamp tells the FE when " +
                            "the next attempt will be accepted; `retryAfterSeconds` is the same " +
                            "deadline expressed in seconds from now and is mirrored in the " +
                            "`Retry-After` header. A successful login on a non-locked account " +
                            "resets the strike counter; an expired lockout resets it on the next " +
                            "attempt.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Account locked", value = """
                                    {
                                      "code": "423 LOCKED",
                                      "message": "Account temporarily locked due to too many failed login attempts",
                                      "data": {
                                        "lockedUntil": "2026-05-19T14:05:00Z",
                                        "retryAfterSeconds": 1800
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429",
                    description = "Rate limit exceeded on this identifier or source IP. Body contains a " +
                            "`retryAfterSeconds` hint; the same value is mirrored in the `Retry-After` header.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Too many login attempts", value = """
                                    {
                                      "code": "429 TOO_MANY_REQUESTS",
                                      "message": "Too many login attempts on this account; try again shortly",
                                      "data": { "retryAfterSeconds": 60 }
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<AuthResponseDTO>> login(
            HttpServletRequest httpRequest,
            @Valid @RequestBody LoginRequestDTO request,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
            @RequestHeader(value = "X-Device-Trust-Token", required = false) String deviceTrustToken,
            @RequestHeader(value = "X-Auth-Channel", required = false) String authChannel) {
        // Affinity check FIRST — drop wrong-cell calls before the Redis rate
        // limiter hit. Email identifiers fall through (we can't resolve a
        // country from an email); JWT affinity catches them post-auth.
        cellAffinityChecker.requireDomesticIfMsisdn(request.getIdentifier());
        loginRateLimiter.checkLogin(request.getIdentifier(), rateLimitKey(httpRequest));
        // Untrusted, client-supplied header — clamp to WEB/MOBILE so a public
        // caller cannot assert USSD/WhatsApp to switch the second factor off
        // (MfaPolicy treats those channels as MFA-free). See AuthChannel.forPublicLogin.
        com.innbucks.userservice.security.AuthChannel channel =
                com.innbucks.userservice.security.AuthChannel.forPublicLogin(authChannel);
        log.info("Received login request identifier={} hasDeviceId={} hasTrustToken={} channel={}",
                com.innbucks.userservice.util.MsisdnMasking.mask(request.getIdentifier()),
                deviceId != null && !deviceId.isBlank(),
                deviceTrustToken != null && !deviceTrustToken.isBlank(), channel);
        AuthResponseDTO response = authService.login(request, deviceId, deviceTrustToken, channel, auditContext(httpRequest));
        if (Boolean.TRUE.equals(response.getMfaEnrollmentRequired())) {
            return ResponseEntity.ok(ApiResult.ok("Enrol in 2FA to continue", response));
        }
        if (response.isMfaRequired()) {
            return ResponseEntity.ok(ApiResult.ok("Enter your 2FA code to continue", response));
        }
        log.info("Login successful roles={}", response.getRoles());
        return ResponseEntity.ok(ApiResult.ok("Login successful", response));
    }

    @PostMapping("/login/mfa")
    @SecurityRequirements()
    @Operation(summary = "Complete a 2FA-required login (step 2)",
            description = """
                    Submits the 6-digit TOTP code (or a one-time backup code) plus the `mfaToken` returned
                    by step-1 (`POST /auth/login`). On success the response is the full
                    `AuthResponse` — `token` + `refreshToken` populated and the user is signed in.

                    The mfaToken is single-purpose and short-lived (~5 minutes). It survives a mistyped code
                    (retry with the same token), but a SUCCESSFUL verify spends it — it cannot be presented
                    again. It is also ended by anything that ends the account's sessions in between (a newer
                    login, a password or role change, an admin 2FA reset): both answer
                    `400 "mfaToken is invalid or expired"` and the FE must restart from `/auth/login`. If the
                    account was deactivated in between, the answer is `401 account_inactive` instead.

                    **Remember this device:** set `rememberDevice=true` in the body AND send the `X-Device-Id`
                    header. The response then carries a one-time `deviceTrustToken` (+ `deviceTrustExpiresAt`).
                    Store it and send it on future logins via the `X-Device-Trust-Token` header (with the same
                    `X-Device-Id`) to skip the 2FA challenge for up to the configured number of days (default 30).
                    The trust token is shown ONCE and is cleared automatically when the password is changed or
                    MFA is disabled/reset.
                    """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Login completed",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "200 OK", "message": "Login successful",
                                      "data": { "token": "eyJ...", "refreshToken": "eyJ...", "roles": ["CALL_CENTER_AGENT"],
                                                "permissions": ["device-security:read", "device-security:manage"] } }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Wrong code, or an mfaToken that is expired, already spent, ended by a newer " +
                            "session change, or minted for the other step",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Wrong code", value = """
                                            { "code": "400 BAD_REQUEST", "message": "That code didn't match. Try the next one your app shows.", "data": null }
                                            """),
                                    @ExampleObject(name = "Expired, spent or ended mfaToken", value = """
                                            { "code": "400 BAD_REQUEST", "message": "mfaToken is invalid or expired", "data": null }
                                            """),
                                    @ExampleObject(name = "Wrong-purpose mfaToken", value = """
                                            { "code": "400 BAD_REQUEST", "message": "mfaToken purpose mismatch", "data": null }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "The account was deactivated after the password step",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Account deactivated", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account has been deactivated. Contact your administrator to restore access.",
                                              "data": { "errorCode": "account_inactive" }
                                            }
                                            """),
                                    @ExampleObject(name = "Staff invite not yet redeemed", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account hasn't been set up yet. Use the invite link we emailed you to set a password.",
                                              "data": { "errorCode": "staff_invite_pending" }
                                            }
                                            """)
                            }))
    })
    public ResponseEntity<ApiResult<AuthResponseDTO>> loginMfa(
            HttpServletRequest httpRequest,
            @Valid @RequestBody MfaVerifyRequestDTO request,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId) {
        AuthResponseDTO response = authService.completeLoginWithMfa(
                request.getMfaToken(), request.getCode(), deviceId,
                request.isRememberDevice(), auditContext(httpRequest));
        return ResponseEntity.ok(ApiResult.ok("Login successful", response));
    }

    @PostMapping("/mfa/enroll/start")
    @SecurityRequirements()
    @Operation(summary = "Begin 2FA enrolment (returns QR + secret)",
            description = """
                    Gated by the `mfaToken` returned by `/auth/login` with `mfaEnrollmentRequired=true`.
                    Generates a fresh TOTP secret, persists it (encrypted) against the account, and returns
                    the otpauth:// URI + a PNG QR code (Base64) the FE renders for the user to scan with
                    Google Authenticator / Authy / etc. The FE then collects the first 6-digit code and
                    POSTs it to `/auth/mfa/enroll/complete` together with the echoed `mfaToken`.

                    Calling this a second time replaces the pending secret (the user's app would have to
                    rescan) — useful when the user closes the screen before finishing.
                    """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Enrolment started",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "200 OK", "message": "Enrolment started",
                                      "data": { "secret": "JBSWY3DPEHPK3PXP",
                                                "otpauthUri": "otpauth://totp/InnBucks:alice%40example.com?secret=JBSWY3DPEHPK3PXP&issuer=InnBucks",
                                                "qrPngBase64": "iVBORw0KGgo...", "mfaToken": "eyJ..." } }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "mfaToken missing / wrong purpose / expired / ended by a later session change",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Wrong-purpose mfaToken", value = """
                                            { "code": "400 BAD_REQUEST", "message": "mfaToken purpose mismatch", "data": null }
                                            """),
                                    @ExampleObject(name = "Expired or ended mfaToken", value = """
                                            { "code": "400 BAD_REQUEST", "message": "mfaToken is invalid or expired", "data": null }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "The account was deactivated after the password step",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Account deactivated", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account has been deactivated. Contact your administrator to restore access.",
                                              "data": { "errorCode": "account_inactive" }
                                            }
                                            """)
                            }))
    })
    public ResponseEntity<ApiResult<MfaEnrollStartResponseDTO>> enrollStart(
            @Valid @RequestBody MfaEnrollStartRequestDTO request) {
        Long userId = mfaTokenService.verify(request.getMfaToken(),
                com.innbucks.userservice.security.MfaTokenService.Purpose.ENROLLMENT);
        MfaService.EnrollmentStart started = mfaService.startEnrollment(userId);
        MfaEnrollStartResponseDTO body = new MfaEnrollStartResponseDTO(
                started.secret(), started.otpauthUri(), started.qrPngBase64(), request.getMfaToken());
        return ResponseEntity.ok(ApiResult.ok("Enrolment started", body));
    }

    @PostMapping("/mfa/enroll/complete")
    @SecurityRequirements()
    @Operation(summary = "Finish 2FA enrolment (verify first code, receive backup codes + tokens)",
            description = """
                    Submits the first 6-digit code from the authenticator app to confirm the user actually
                    has the secret loaded. On success the response carries the real access + refresh tokens
                    (the FE handles them exactly like a normal login response) PLUS a one-time list of 10
                    single-use backup codes. **The backup codes are shown ONCE — the FE must prompt the
                    user to save them.**

                    The `mfaToken` is spent by a success: submitting it again (a double tap, a retried
                    request) answers `400 mfaToken is invalid or expired`, and only the first response
                    carries a session. A wrong code changes nothing — nothing is enrolled and the same
                    `mfaToken` works for the next attempt.
                    """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Enrolment complete",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "200 OK", "message": "MFA enabled",
                                      "data": { "token": "eyJ...", "refreshToken": "eyJ...",
                                                "backupCodes": ["X4Q7-K9F2-A3B1-M8H6", "..."],
                                                "permissions": [],
                                                "organizationId": "7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e5f",
                                                "organizationRole": "ADMIN",
                                                "organizationProducts": ["loyalty", "marketplace"] } }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Wrong code, or an mfaToken that is expired, already used to finish enrolment, " +
                            "or ended by a later session change",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Wrong code", value = """
                                            { "code": "400 BAD_REQUEST", "message": "That code didn't match. Try the next one your app shows.", "data": null }
                                            """),
                                    @ExampleObject(name = "Expired, spent or ended mfaToken", value = """
                                            { "code": "400 BAD_REQUEST", "message": "mfaToken is invalid or expired", "data": null }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "The account was deactivated after the password step",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Account deactivated", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account has been deactivated. Contact your administrator to restore access.",
                                              "data": { "errorCode": "account_inactive" }
                                            }
                                            """),
                                    @ExampleObject(name = "Staff invite not yet redeemed", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account hasn't been set up yet. Use the invite link we emailed you to set a password.",
                                              "data": { "errorCode": "staff_invite_pending" }
                                            }
                                            """)
                            }))
    })
    public ResponseEntity<ApiResult<MfaEnrollCompleteResponseDTO>> enrollComplete(
            HttpServletRequest httpRequest,
            @Valid @RequestBody MfaVerifyRequestDTO request,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId) {
        // One transaction that spends the PRESENTED enrolment token (its own `tv`),
        // enrols, and mints — so a double submit cannot end in two sessions and a
        // refusal enrols nothing. See AuthService.completeEnrollmentAndSignIn.
        AuthService.EnrollmentSignIn signedIn = authService.completeEnrollmentAndSignIn(
                request.getMfaToken(), request.getCode(), deviceId, auditContext(httpRequest));
        return ResponseEntity.ok(ApiResult.ok("MFA enabled",
                MfaEnrollCompleteResponseDTO.from(signedIn.session(), signedIn.backupCodes())));
    }

    @PostMapping("/mfa/disable")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Disable MFA on the caller's account",
            description = """
                    Authenticated. Requires a fresh TOTP/backup code so a stolen access token alone can't
                    turn MFA off. System users cannot disable MFA via this endpoint — their policy requires
                    it; an admin must use `/admin/users/{id}/mfa/reset` instead.
                    """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "MFA disabled",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "200 OK", "message": "MFA disabled", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Wrong code",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "400 BAD_REQUEST", "message": "That code didn't match. MFA was not disabled.", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "No Bearer token, a deactivated account, or a session a later sign-in, "
                            + "sign-out or account change has ended",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Missing Bearer token", value = """
                                            { "code": "401 UNAUTHORIZED", "message": "Missing Bearer token", "data": null }
                                            """),
                                    @ExampleObject(name = "Account deactivated", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account has been deactivated. Contact your administrator to restore access.",
                                              "data": { "errorCode": "account_inactive" }
                                            }
                                            """),
                                    @ExampleObject(name = "Session ended", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This session has ended. Please sign in again.",
                                              "data": { "errorCode": "session_superseded" }
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Caller's role requires MFA — only an admin can reset",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "Your role requires MFA. An administrator must reset it via /admin/users/{id}/mfa/reset.", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<Void>> disableMfa(HttpServletRequest httpRequest,
                                                      @Valid @RequestBody MfaDisableRequestDTO request) {
        String authHeader = httpRequest.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Missing Bearer token"));
        }
        String token = authHeader.substring(7);
        // FC-94: a refresh token is never an access token, here as in JwtFilter.
        if (jwtUtil.isRefreshToken(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Token is invalid or expired"));
        }
        if (isGateSession(token)) {
            return gateSessionOnly();
        }
        String subject = jwtUtil.extractEmail(token);
        // JwtFilter skips /auth, so hold this Bearer token to the same
        // (token_version, active) gate it applies everywhere else: a deactivated
        // account (401 account_inactive) or an ended session (401
        // session_superseded) must not be able to switch the second factor off.
        tokenRevocationService.requireCurrentSession(subject, jwtUtil.extractTokenVersion(token));
        com.innbucks.userservice.entity.User caller = (subject != null && subject.contains("@")
                ? userRepository.findByEmail(subject)
                : userRepository.findByPhoneNumber(subject))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found"));
        // System users can't self-disable; their policy requires MFA.
        if (mfaPolicy.required(caller, com.innbucks.userservice.security.AuthChannel.WEB)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResult.error(HttpStatus.FORBIDDEN,
                            "Your role requires MFA. An administrator must reset it via /admin/users/{id}/mfa/reset."));
        }
        mfaService.disable(caller.getId(), request.getCode());
        return ResponseEntity.ok(ApiResult.ok("MFA disabled", null));
    }

    @PostMapping("/refresh")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Rotate refresh token (and pick up updated tier/verified)",
            description = """
                    Exchanges a refresh token for a brand-new access token + refresh token pair.
                    Reads the latest `tier`, `verified`, roles and bundles from the database,
                    so this is the way to pick up a tier upgrade (e.g. tier 1 → tier 2)
                    without a full re-login.

                    **Required bearer token type:** must be the `refreshToken` returned by
                    `/auth/login` (or by a previous call to `/auth/refresh`). Access tokens
                    are rejected with HTTP 400 — they cannot be used for refresh.

                    **Strict rotation with reuse detection:** every call consumes the supplied
                    refresh token (it is marked revoked and CANNOT be used again) and mints a
                    fresh one linked to the same family. If a refresh token that has already
                    been rotated is presented again, the entire token family is revoked
                    immediately — this catches credential theft. After family revocation, the
                    user must log in again to get a new family.

                    Clients should treat the response as a complete replacement: discard the
                    old refresh token the moment the new one is received and store the new
                    `refreshToken` atomically alongside the new access `token`.

                    **Deactivated accounts:** once an administrator deactivates the account, every
                    refresh answers `401` with `errorCode: account_inactive` (checked before replay
                    detection, so it is never mistaken for token theft) and every refresh token the
                    account still holds is revoked. Drop the stored tokens and go to sign-in.
                    """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Fresh token issued",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Token refreshed",
                                      "data": {
                                        "token": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIrMjYzNzcxMjM0NTY3Iiwicm9sZXMiOlsiQ1VTVE9NRVIiXSwic2VydmljZXMiOltdLCJ0aWVyIjoyLCJ2ZXJpZmllZCI6ZmFsc2UsInBob25lTnVtYmVyIjoiKzI2Mzc3MTIzNDU2NyIsImZpcnN0TmFtZSI6IkphbmUiLCJsYXN0TmFtZSI6IkRvZSIsImlhdCI6MTcxNTY2OTIwMCwiZXhwIjoxNzE1NzU1NjAwfQ.access-signature",
                                        "refreshToken": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIrMjYzNzcxMjM0NTY3IiwidHlwZSI6InJlZnJlc2giLCJpYXQiOjE3MTU2NjkyMDAsImV4cCI6MTcxNjI3NDAwMH0.refresh-signature",
                                        "roles": ["CUSTOMER"],
                                        "permissions": [],
                                        "defaultServices": [],
                                        "mfaRequired": false,
                                        "tier": 2,
                                        "verified": false
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Refresh token is invalid, expired, not of type=refresh, or has already been rotated " +
                            "(reuse — the entire family is revoked).",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Already rotated (reuse)", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Refresh token reuse detected; family revoked",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Wrong token type", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Not a refresh token",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Expired or unknown", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Refresh token not recognised",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing or malformed bearer header, or the account has been DEACTIVATED. " +
                            "A deactivated account's refresh is refused every time and every refresh token it " +
                            "still holds is revoked — drop the stored tokens and send the user to sign-in; " +
                            "retrying cannot succeed.",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Account deactivated", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account has been deactivated. Contact your administrator to restore access.",
                                              "data": { "errorCode": "account_inactive" }
                                            }
                                            """),
                                    @ExampleObject(name = "Staff invite not yet redeemed", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account hasn't been set up yet. Use the invite link we emailed you to set a password.",
                                              "data": { "errorCode": "staff_invite_pending" }
                                            }
                                            """),
                                    @ExampleObject(name = "Missing bearer header", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "Missing Bearer token",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429",
                    description = "Rate limit exceeded on this refresh-token subject or source IP. " +
                            "Body carries the same `retryAfterSeconds` value as the `Retry-After` header.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Too many refresh attempts", value = """
                                    {
                                      "code": "429 TOO_MANY_REQUESTS",
                                      "message": "Too many refresh attempts from this address; try again shortly",
                                      "data": { "retryAfterSeconds": 60 }
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<AuthResponseDTO>> refresh(
            HttpServletRequest request,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Missing Bearer token"));
        }
        String token = authHeader.substring(7);
        // Rate-limit BEFORE attempting rotation. extractEmail returns
        // null on a malformed/expired token — the per-IP bucket still
        // counts so a host spamming garbage tokens gets throttled.
        String subject = safeSubject(token);
        loginRateLimiter.checkRefresh(subject, rateLimitKey(request));
        AuthResponseDTO response = authService.refresh(token, deviceId, auditContext(request));
        return ResponseEntity.ok(ApiResult.ok("Token refreshed", response));
    }

    @PostMapping("/organization-context")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Choose the organization this session acts for",
            description = """
                    Moves the session into one of the caller's organizations and returns a fresh
                    access + refresh token pair whose `orgId` / `orgRole` / `products` claims name it.

                    **Call it when** the login or refresh response carries
                    `organizationSelectionRequired: true` (the account belongs to several
                    organizations), or when the user picks a different organization from the
                    switcher. An account with exactly one organization never needs it — that
                    one is chosen automatically.

                    **Same contract as `/auth/refresh`:** the bearer token is the `refreshToken`,
                    `X-Device-Id` must match the device the session was issued to, and the
                    presented refresh token is consumed. Replace both tokens atomically.

                    **A refusal leaves the session intact.** If the caller does not belong to the
                    organization, or it is suspended, nothing is consumed and the presented
                    refresh token keeps working.

                    Sessions from a phone proof (`POST /auth/exchange`, the super app) cannot act
                    for a business and are refused.
                    """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Session now acts for the chosen organization",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Organization selected",
                                      "data": {
                                        "token": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJydWRvQGNoaWt3YW5oYS10cmFkZXJzLmNvLnp3Iiwib3JnSWQiOiI3YjFlMmM0ZC05ZjNhLTRlNWItOGM2ZC0wYTFiMmMzZDRlNWYiLCJvcmdSb2xlIjoiT1dORVIiLCJwcm9kdWN0cyI6WyJtYXJrZXRwbGFjZSJdfQ.access-signature",
                                        "refreshToken": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJydWRvQGNoaWt3YW5oYS10cmFkZXJzLmNvLnp3IiwidHlwZSI6InJlZnJlc2gifQ.refresh-signature",
                                        "email": "rudo@chikwanha-traders.co.zw",
                                        "roles": ["MERCHANT_ADMIN"],
                                        "permissions": ["shop-admins:write", "shop-staff:read", "shop-staff:merchant:read", "shop-staff:password:reset"],
                                        "defaultServices": ["marketplace"],
                                        "mfaRequired": false,
                                        "mustChangePassword": false,
                                        "tier": 4,
                                        "verified": true,
                                        "organizationId": "7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e5f",
                                        "organizationRole": "OWNER",
                                        "organizationProducts": ["marketplace"]
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Body invalid, or the refresh token was already rotated (reuse — family revoked)",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "No organization named", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "organizationId": "organizationId is required" }
                                            }
                                            """),
                                    @ExampleObject(name = "Already rotated (reuse)", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Refresh token reuse detected; family revoked",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Missing or malformed bearer header, or the account has been DEACTIVATED " +
                            "(same answer as /auth/refresh: every refresh token the account holds is revoked).",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Account deactivated", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account has been deactivated. Contact your administrator to restore access.",
                                              "data": { "errorCode": "account_inactive" }
                                            }
                                            """),
                                    @ExampleObject(name = "Staff invite not yet redeemed", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account hasn't been set up yet. Use the invite link we emailed you to set a password.",
                                              "data": { "errorCode": "staff_invite_pending" }
                                            }
                                            """),
                                    @ExampleObject(name = "Missing bearer header", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "Missing Bearer token",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "The organization is suspended, the session is a phone proof, or the account "
                            + "must enrol in 2FA first. The presented refresh token is NOT consumed on the "
                            + "first two.",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Suspended organization", value = """
                                            {
                                              "code": "403 FORBIDDEN",
                                              "message": "This organization is suspended. Contact support.",
                                              "data": { "errorCode": "organization_suspended" }
                                            }
                                            """),
                                    @ExampleObject(name = "Phone-proof session", value = """
                                            {
                                              "code": "403 FORBIDDEN",
                                              "message": "This session can't act for a business. Sign in with your password to do that.",
                                              "data": { "errorCode": "organization_context_not_allowed" }
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "The caller does not belong to that organization, or it does not exist — "
                            + "deliberately the same answer. Nothing is consumed.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "We couldn't find that organization.",
                                      "data": { "errorCode": "organization_not_found" }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429",
                    description = "Same limiter as /auth/refresh.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "429 TOO_MANY_REQUESTS",
                                      "message": "Too many refresh attempts from this address; try again shortly",
                                      "data": { "retryAfterSeconds": 60 }
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<AuthResponseDTO>> selectOrganization(
            HttpServletRequest request,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
            @jakarta.validation.Valid @RequestBody
            com.innbucks.userservice.dto.OrganizationDTOs.SelectOrganizationRequest body) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Missing Bearer token"));
        }
        String token = authHeader.substring(7);
        // Same limiter as /auth/refresh: this is a rotation, and it must not be a
        // way around the refresh budget.
        loginRateLimiter.checkRefresh(safeSubject(token), rateLimitKey(request));
        AuthResponseDTO response = authService.switchOrganization(token, deviceId,
                body.getOrganizationId(), auditContext(request));
        return ResponseEntity.ok(ApiResult.ok("Organization selected", response));
    }

    @ExceptionHandler(LoginRateLimiter.RateLimitedException.class)
    public ResponseEntity<ApiResult<RateLimitDetail>> handleRateLimited(
            LoginRateLimiter.RateLimitedException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Integer.toString(ex.getRetryAfterSeconds()))
                .body(ApiResult.of(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage(),
                        new RateLimitDetail(ex.getRetryAfterSeconds())));
    }

    @ExceptionHandler(AuthService.AccountLockedException.class)
    public ResponseEntity<ApiResult<AccountLockedDetail>> handleAccountLocked(
            AuthService.AccountLockedException ex) {
        long retryAfterSeconds = Math.max(0,
                java.time.Duration.between(java.time.Instant.now(), ex.getLockedUntil()).getSeconds());
        return ResponseEntity.status(HttpStatus.LOCKED)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds))
                .body(ApiResult.of(HttpStatus.LOCKED, ex.getMessage(),
                        new AccountLockedDetail(ex.getLockedUntil(), retryAfterSeconds)));
    }

    /**
     * Body payload for 429 responses. The seconds hint matches the
     * {@code Retry-After} header; clients that already display friendly
     * countdowns can read either source.
     */
    public record RateLimitDetail(int retryAfterSeconds) {}

    /**
     * Body payload for 423 LOCKED responses. {@code lockedUntil} is the
     * absolute ISO-8601 deadline (FE can render a countdown);
     * {@code retryAfterSeconds} is the same deadline expressed as
     * seconds-from-now and is mirrored in the {@code Retry-After}
     * header. Both fields stay in the body even when the header is
     * present so a relative-clock FE has a fallback.
     */
    public record AccountLockedDetail(java.time.Instant lockedUntil, long retryAfterSeconds) {}

    /**
     * Stamp the audit row with the request's source IP + user agent.
     * The address {@link #clientIp} resolves ({@code X-Real-IP}, FC-92).
     */
    /**
     * A gate sign-in's session (V57) is refused by JwtFilter on every path it
     * reads; these two handlers read their own Bearer under the {@code /auth}
     * skip, so they refuse it themselves. Each already needs the password or the
     * second factor, so this is the same answer everywhere rather than the only
     * guard. An unparseable token is left to the handler's own checks.
     */
    private boolean isGateSession(String token) {
        try {
            return com.innbucks.userservice.security.GateSession.isGateSession(jwtUtil.extractRoles(token));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static <T> ResponseEntity<ApiResult<T>> gateSessionOnly() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResult.error(HttpStatus.FORBIDDEN, "This sign-in only works for gate scanning."));
    }

    private static AuditContext auditContext(HttpServletRequest request) {
        return new AuditContext(clientIp(request), request.getHeader("User-Agent"), rateLimitKey(request));
    }

    /**
     * The caller's address for the audit row: nginx's {@code X-Real-IP} when it
     * is a usable literal, else the remote address (FC-92). Never
     * {@code X-Forwarded-For}, which the gateway strips.
     */
    private static String clientIp(HttpServletRequest request) {
        return com.innbucks.userservice.security.ClientAddress.forAudit(request);
    }

    /**
     * The key the per-address login and refresh caps count this caller under
     * (FC-92): {@code X-Real-IP}, an IPv6 client by its /64. It used to be the
     * gateway pod's address for everyone, so one caller could exhaust the cap
     * for the whole cell.
     */
    private static String rateLimitKey(HttpServletRequest request) {
        return com.innbucks.userservice.security.ClientAddress.rateLimitKey(request);
    }

    private String safeSubject(String token) {
        try {
            return jwtUtil.extractEmail(token);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    @PostMapping("/change-password")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Change the caller's password",
            description = """
                    Replaces the current password with a new one. Both `currentPassword` and `newPassword`
                    are required — the current password is checked against the stored hash to prevent a
                    stolen-token attacker from locking the legitimate user out.

                    Used by system users to replace the one-time temporary password they were issued at
                    onboarding (delivered over email/SMS), and by any logged-in user who wants to rotate
                    their password.

                    **Wrong current passwords are counted for the account.** After 7 of them the change is
                    refused with 423 for 30 minutes (`data.lockedUntil`, `data.retryAfterSeconds`), and the
                    owner gets a security alert. Signing in still works while it is locked, and resetting
                    the password with `POST /auth/forgot-password` lifts the lock at once.

                    At most 5 tries a minute for the account from one address, and 20 a minute from one
                    address: past that it is 429 with `data.retryAfterSeconds`.

                    **On success the caller is forced to re-authenticate**: the access token used for this
                    call is added to the denylist, every refresh token for the user is revoked, and the
                    user's `token_version` is bumped so any other cached JWT is rejected fleet-wide. The
                    FE must redirect to the login screen and obtain fresh tokens with the new password.
                    """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Password changed",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Password changed",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Validation failure, wrong current password, or new password matches the current one",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Wrong current password", value = """
                                            { "code": "400 BAD_REQUEST", "message": "Current password does not match", "data": null }
                                            """),
                                    @ExampleObject(name = "Same as the current password", value = """
                                            { "code": "400 BAD_REQUEST", "message": "New password must differ from current password", "data": null }
                                            """),
                                    @ExampleObject(name = "Expired or malformed token", value = """
                                            { "code": "400 BAD_REQUEST", "message": "Invalid or expired token", "data": null }
                                            """),
                                    @ExampleObject(name = "Validation failed", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "currentPassword": "currentPassword must be at most 128 characters" }
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "A gate-scanning session (`POST /auth/gate/sign-in`)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Gate session", value = """
                                    { "code": "403 FORBIDDEN", "message": "This sign-in only works for gate scanning.", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "423",
                    description = "Too many wrong current passwords. `Retry-After` carries the same seconds as "
                            + "the body.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Locked", value = """
                                    {
                                      "code": "423 LOCKED",
                                      "message": "You entered the wrong current password too many times. Try again later, or use Forgot password on the sign-in page.",
                                      "data": {
                                        "lockedUntil": "2026-12-25T10:30:00Z",
                                        "retryAfterSeconds": 1800
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429",
                    description = "Too many tries from this address, or on this account from this address. "
                            + "`Retry-After` carries the same seconds as the body.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Too many tries", value = """
                                    {
                                      "code": "429 TOO_MANY_REQUESTS",
                                      "message": "Too many change-password attempts on this account; try again shortly",
                                      "data": { "retryAfterSeconds": 60 }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "No Bearer token, a deactivated account, or a session a later sign-in, "
                            + "sign-out or account change has ended",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Missing Bearer token", value = """
                                            { "code": "401 UNAUTHORIZED", "message": "Missing Bearer token", "data": null }
                                            """),
                                    @ExampleObject(name = "Account deactivated", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This account has been deactivated. Contact your administrator to restore access.",
                                              "data": { "errorCode": "account_inactive" }
                                            }
                                            """),
                                    @ExampleObject(name = "Session ended", value = """
                                            {
                                              "code": "401 UNAUTHORIZED",
                                              "message": "This session has ended. Please sign in again.",
                                              "data": { "errorCode": "session_superseded" }
                                            }
                                            """)
                            }))
    })
    public ResponseEntity<ApiResult<Void>> changePassword(HttpServletRequest request,
                                                          @Valid @RequestBody ChangePasswordRequestDTO body) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Missing Bearer token"));
        }
        String token = authHeader.substring(7);
        if (isGateSession(token)) {
            return gateSessionOnly();
        }
        // Before the token is even read: each try costs a password hash.
        loginRateLimiter.checkChangePassword(safeSubject(token), rateLimitKey(request));
        authService.changePassword(token, body, auditContext(request));
        return ResponseEntity.ok(ApiResult.ok("Password changed", null));
    }

    @PostMapping("/logout")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Logout",
            description = """
                    Revokes the JWT supplied in the `Authorization: Bearer <token>` header.

                    The token's SHA-256 hash is added to a server-side denylist. Any subsequent request
                    to user-service that presents the same token will be treated as unauthenticated.

                    **Full session teardown:** logout also bumps the user's `token_version` (published to
                    the shared Redis so every service — booking, seat, event, payment, loyalty — rejects
                    the just-logged-out access token immediately, not only after its TTL) and revokes every
                    refresh-token family, so a cached refresh token cannot mint a new access token after
                    logout. "Remember this device" trust is intentionally preserved for the next login.
                    The client should still delete its stored tokens.

                    **Only the token's own session matters.** A token whose session has already ended (signed
                    out, or replaced by a newer sign-in) answers the same 200 and ends nothing else, so it can
                    never sign out a session started since.

                    Safe to call multiple times — revoking an already-revoked token is a no-op.
                    """)
            @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Token revoked",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(name = "Logout successful", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Logout successful",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Missing or malformed Authorization header, or token already expired")
    })
    public ResponseEntity<ApiResult<Void>> logout(HttpServletRequest request) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.badRequest()
                    .body(ApiResult.error(HttpStatus.BAD_REQUEST, "Missing Bearer token"));
        }
        String token = authHeader.substring(7);
        boolean newlyRevoked = tokenRevocationService.revoke(token);
        if (newlyRevoked) {
            // A07: tear down the session, not just the one access token. Bumps
            // token_version (fleet-wide kill switch via shared Redis) and revokes
            // every refresh-token family so a cached refresh token can't outlive
            // the logout. Only for a token not signed out before, and only while
            // its own session is still going (AuthService decides that).
            authService.revokeSessionOnLogout(token);
            // Audit attribution from the bearer's subject — the token is
            // already valid enough to reach this point (the controller
            // doesn't verify it further; revoke is idempotent).
            String subject = safeSubject(token);
            auditService.recordSuccess(
                    AuditEventType.AUTH_LOGOUT,
                    subject, AuditService.ACTOR_TYPE_USER,
                    subject, AuditService.TARGET_TYPE_USER,
                    null, auditContext(request));
        } else if (unauditedRefusals != null) {
            // The same token signed out again (2026-12-17): nothing new happened,
            // and a loop of it would otherwise write a chain row per request.
            unauditedRefusals.count(com.innbucks.userservice.service.UnauditedRefusals.Kind.LOGOUT_ALREADY_REVOKED);
        }
        log.info("Logout successful");
        return ResponseEntity.ok(ApiResult.ok("Logout successful", null));
    }

    @PostMapping("/customer/register")
    @SecurityRequirements()
    @Operation(summary = "Customer registration - Tier 1",
            description = "Tier 1: Creates a customer account with phone number and password only. " +
                    "Does NOT return a JWT token — customers authenticate separately via POST /auth/login.")
    @ApiResponses(@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201",
            description = "Customer created; OTP dispatched to the phone for verification.",
            content = @Content(mediaType = "application/json",
                    examples = @ExampleObject(value = """
                            {
                              "code": "201 CREATED",
                              "message": "Customer tier 1 registration successful",
                              "data": {
                                "userId": 42,
                                "phoneNumber": "+263771234567",
                                "tier": 1,
                                "verified": false,
                                "nextStep": "Verify phone at /auth/otp/verify, then submit personal details at /auth/customer/register/tier2"
                              }
                            }
                            """))))
    public ResponseEntity<ApiResult<CustomerRegistrationResponseDTO>> customerTier1(
            @Valid @RequestBody CustomerTier1RegisterDTO request) {
        cellAffinityChecker.requireDomesticMsisdn(request.getPhoneNumber());
        CustomerRegistrationResponseDTO response = customerService.registerTier1(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Customer tier 1 registration successful", response));
    }

    @PostMapping("/customer/register/tier2")
    @SecurityRequirements()
    @Operation(summary = "Customer registration - Tier 2",
            description = "Tier 2: Captures full name, date of birth, gender, national ID, email, structured " +
                    "postal address, and an open `clientCustomFields` map. The `msisdn` field identifies the " +
                    "Tier-1 customer to upgrade (phone supplied at /auth/customer/register).")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Tier 2 complete.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Customer tier 2 registration successful",
                                      "data": {
                                        "userId": 42,
                                        "phoneNumber": "0712345678",
                                        "tier": 2,
                                        "verified": false,
                                        "nextStep": "Submit biometrics and device registration at /auth/customer/register/tier3"
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Validation failure, no Tier-1 customer matches the supplied `msisdn`, an "
                            + "InnBucks staff address, or another account already holds the email (in any "
                            + "letter case).",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "No such customer", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Customer not found for the supplied phone number",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "An InnBucks staff address", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "InnBucks staff addresses can't be used here. Your administrator will invite you.",
                                      "data": { "errorCode": "email_domain_reserved", "field": "email" }
                                    }
                                    """),
                                    @ExampleObject(name = "Email held by another account", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Email already registered",
                                      "data": null
                                    }
                                    """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
                    description = "The number belongs to an InnBucks staff account, whose email is never changed here.",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Staff account", value = """
                                    {
                                      "code": "409 CONFLICT",
                                      "message": "This number belongs to an InnBucks staff account, which can't be registered as a customer.",
                                      "data": { "errorCode": "staff_account_not_eligible" }
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<CustomerRegistrationResponseDTO>> customerTier2(
            @Valid @RequestBody CustomerTier2RegisterDTO request) {
        CustomerRegistrationResponseDTO response = customerService.registerTier2(request);
        return ResponseEntity.ok(ApiResult.ok("Customer tier 2 registration successful", response));
    }

    @PostMapping("/customer/register/tier3")
    @SecurityRequirements()
    @Operation(summary = "Customer registration - Tier 3",
            description = "Tier 3: Captures biometrics reference and registers a device for the customer.")
    @ApiResponses(@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Tier 3 complete.",
            content = @Content(mediaType = "application/json",
                    examples = @ExampleObject(value = """
                            {
                              "code": "200 OK",
                              "message": "Customer tier 3 registration successful",
                              "data": {
                                "userId": 42,
                                "phoneNumber": "+263771234567",
                                "tier": 3,
                                "verified": false,
                                "nextStep": "Upload verification documents at /auth/customer/register/tier4"
                              }
                            }
                            """))))
    public ResponseEntity<ApiResult<CustomerRegistrationResponseDTO>> customerTier3(
            @RequestParam("phoneNumber") String phoneNumber,
            @Valid @RequestBody CustomerTier3RegisterDTO request) {
        CustomerRegistrationResponseDTO response = customerService.registerTier3(phoneNumber, request);
        return ResponseEntity.ok(ApiResult.ok("Customer tier 3 registration successful", response));
    }

    @PostMapping("/customer/register/tier4")
    @SecurityRequirements()
    @Operation(summary = "Customer registration - Tier 4 (verification)",
            description = "Tier 4: Captures uploaded ID document, proof of residence, and passport document paths and marks the customer as verified.")
    @ApiResponses(@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Tier 4 verification complete.",
            content = @Content(mediaType = "application/json",
                    examples = @ExampleObject(value = """
                            {
                              "code": "200 OK",
                              "message": "Customer verification complete",
                              "data": {
                                "userId": 42,
                                "phoneNumber": "+263771234567",
                                "tier": 4,
                                "verified": true
                              }
                            }
                            """))))
    public ResponseEntity<ApiResult<CustomerRegistrationResponseDTO>> customerTier4(
            @RequestParam("phoneNumber") String phoneNumber,
            @Valid @RequestBody CustomerTier4RegisterDTO request) {
        CustomerRegistrationResponseDTO response = customerService.registerTier4(phoneNumber, request);
        return ResponseEntity.ok(ApiResult.ok("Customer verification complete", response));
    }

    @GetMapping("/customer/tier")
    @SecurityRequirements()
    @Operation(summary = "Get customer registration tier by phone number",
            description = "Returns the customer's current registration tier (1..4) along with the next tier they can progress to. " +
                    "`nextTier` is omitted when the customer is already at the maximum tier (4).")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Customer tier retrieved",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Customer tier retrieved",
                                      "data": {
                                        "phoneNumber": "+263771234567",
                                        "currentTier": 2,
                                        "nextTier": 3
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Customer not found for the supplied phone number")
    })
    public ResponseEntity<ApiResult<CustomerTierResponseDTO>> getCustomerTier(
            @RequestParam("phoneNumber") String phoneNumber) {
        log.info("Get customer tier phone={}", MsisdnMasking.mask(phoneNumber));
        CustomerTierResponseDTO response = customerService.getCustomerTierByPhoneNumber(phoneNumber);
        return ResponseEntity.ok(ApiResult.ok("Customer tier retrieved", response));
    }

    @PostMapping("/otp/request")
    @SecurityRequirements()
    @Operation(summary = "Request (or re-send) an OTP",
            description = """
                    Generates a fresh **random 6-digit OTP** (`SecureRandom`, 000000–999999) for the supplied
                    phone number and sends it out-of-band by **SMS** (with **WhatsApp** as the fallback channel
                    if SMS delivery fails). Any previously-issued OTP for that phone is invalidated.

                    **The OTP is never returned in the API response** — by design, it reaches the customer only
                    on their phone, proving they own the number. The response just acknowledges the request.

                    **Rate limit:** a phone number may request at most **3 OTPs within any 10-minute window**.
                    The 4th request triggers a **30-minute lockout** (HTTP 429). It may also request at most
                    **20 in the 24 hours from its first**; past that, HTTP 429 with the wait until those 24 hours
                    end. A successful OTP verification starts the 10-minute count again (and ends a lockout); it
                    does not reset the 24-hour count.
                    """)
            @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "OTP sent",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(name = "OTP sent", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "OTP sent",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Missing or invalid phone number"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Retry quota or daily limit exceeded — try again after the wait the message gives")
    })
    public ResponseEntity<ApiResult<Void>> requestOtp(@Valid @RequestBody OtpRequestDTO request) {
        cellAffinityChecker.requireDomesticMsisdn(request.getPhoneNumber());
        log.info("OTP request phone={}", MsisdnMasking.mask(request.getPhoneNumber()));
        try {
            otpService.sendOtp(request.getPhoneNumber());
        } catch (OtpService.OtpRateLimitException e) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(ApiResult.error(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
        }
        return ResponseEntity.ok(ApiResult.ok("OTP sent", null));
    }

    @PostMapping("/otp/verify")
    @SecurityRequirements()
    @Operation(summary = "Verify an OTP",
            description = """
                    Verifies the 6-digit OTP for the supplied phone number. On success the OTP is consumed
                    (deleted from the database) and — if the phone belongs to a customer — their
                    `phoneVerified` flag is flipped to `true`. Three wrong submissions invalidate the OTP,
                    forcing the user to request a fresh one.

                    **The OTP is the phone-ownership proof**, so a success also (a) registers the number with
                    loyalty-service — activating every loyalty projection of that phone, so the customer can
                    finally spend what has accrued for them — and (b) returns a **loyalty-scoped bearer
                    token** in `data.loyaltyToken`.

                    That token is for `/loyalty/**` ONLY. It carries **no roles**, so booking, payment, event
                    and seat all reject it — it is not a general login. Send it as
                    `Authorization: Bearer <token>` so the app can use loyalty's **authenticated**
                    transfer/redeem endpoints, which bind every action to the caller's own phone, instead of
                    the unauthenticated `/loyalty/public/**` surface where any caller can name any number.

                    **Do not let this token expire into a second SMS.** Trade it ONCE, immediately, at
                    `POST /loyalty/session/exchange` for a rotating refresh chain (loyalty-service V43); the
                    app then renews silently with `POST /loyalty/session/refresh` and never needs another OTP
                    while it keeps refreshing. Registration is a permanent PHONE-level fact, so the OTP is
                    one SMS per customer for life — but only if the client opens a chain. A client that
                    ignores `/exchange` and re-verifies on expiry pays an SMS every 12 hours, which is the
                    cost this whole flow exists to avoid.
                    """)
            @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "OTP verified and consumed; loyalty session issued",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(name = "OTP verified", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "OTP verified",
                                      "data": {
                                        "phoneNumber": "+263771234567",
                                        "loyaltyToken": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIrMjYzNzcxMjM0NTY3In0.sig",
                                        "expiresInSeconds": 43200
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "OTP invalid or expired",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Rejected", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Invalid or expired OTP",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<OtpVerifyResponseDTO>> verifyOtp(@Valid @RequestBody OtpVerifyDTO request) {
        log.info("OTP verify phone={}", MsisdnMasking.mask(request.getPhoneNumber()));
        boolean ok = otpService.verifyOtp(request.getPhoneNumber(), request.getCode());
        if (!ok) {
            return ResponseEntity.badRequest()
                    .body(ApiResult.error(HttpStatus.BAD_REQUEST, "Invalid or expired OTP"));
        }
        // Scope the token to the number the OTP was VERIFIED against, in the
        // same canonical spelling OtpService keyed the code by — never to a
        // second phone field a caller might also have sent. The proof and the
        // token must name the same number or the token asserts something the
        // OTP did not establish.
        String verifiedPhone = otpService.canonicalPhone(request.getPhoneNumber());
        return ResponseEntity.ok(ApiResult.ok("OTP verified", new OtpVerifyResponseDTO(
                verifiedPhone,
                loyaltySessionTokenIssuer.issue(verifiedPhone),
                loyaltySessionTokenIssuer.ttlSeconds())));
    }

    @PostMapping("/exchange")
    @SecurityRequirements()
    @Operation(summary = "Federated customer login — exchange a middleware assertion for a fleet session",
            description = """
                    **For the super app.** Its customers sign in at the InnBucks middleware, not here, and the
                    middleware's own `accessToken` is not something this fleet can verify. After a successful
                    middleware login, the middleware signs a **short-lived assertion** (RS256, `sub` = the
                    customer's phone, `exp` ≤ 5 minutes) and the app posts it here. On success the response is
                    **exactly what `POST /auth/login` returns** — a CUSTOMER access token plus a refresh token —
                    so everything downstream (marketplace orders, bookings, loyalty's authenticated surface,
                    `/auth/refresh`, `/auth/logout`) works unchanged and cannot tell how the customer proved
                    themselves.

                    **First sign-in creates the customer.** If no account exists for the phone, a tier-1
                    CUSTOMER is created (no password — the customer never chose one), `phoneVerified` is
                    stamped, and loyalty is told, exactly as an OTP verify does. A returning customer is
                    simply signed in.

                    **Only ever a CUSTOMER.** A phone that belongs to a staff account (merchant admin,
                    operator) is refused. Merchants and admins keep logging in with a password via
                    `POST /auth/login`.

                    **One use per assertion.** The `jti` is spent on first use; a replay is refused. Every
                    refusal — bad signature, wrong issuer/audience, expired, over-long lifetime, replay, staff
                    phone, inactive account — is the **same opaque 401**. The client's remedy is always the
                    same: sign in at the middleware again and post the fresh assertion.

                    Send `X-Device-Id` as you do on `/auth/login` so the refresh family binds to the device.

                    Disabled cells answer **404**; a cell where the feature is on but the middleware's public
                    key is not provisioned answers **503**.
                    """)
            @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Assertion accepted; session issued (same shape as /auth/login)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(name = "Customer session", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Login successful",
                                      "data": {
                                        "token": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIrMjYzNzcxMjM0NTY3Iiwicm9sZXMiOlsiQ1VTVE9NRVIiXSwidXNlclV1aWQiOiI2Zjk2MTlmZi04Yjg2LTQwMTEtYjQyZC0wMGMwNGZjOTY0ZmYiLCJwaG9uZU51bWJlciI6IisyNjM3NzEyMzQ1NjciLCJ0aWVyIjoxLCJ2ZXJpZmllZCI6ZmFsc2V9.access-signature",
                                        "refreshToken": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIrMjYzNzcxMjM0NTY3IiwidHlwZSI6InJlZnJlc2gifQ.refresh-signature",
                                        "roles": ["CUSTOMER"],
                                        "permissions": [],
                                        "defaultServices": [],
                                        "mfaRequired": false,
                                        "tier": 1,
                                        "verified": false
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Missing assertion",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "assertion is required",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401",
                    description = "Assertion rejected — deliberately opaque, whatever the reason "
                            + "(signature, issuer/audience, expiry, lifetime, replay, staff phone, inactive account)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "401 UNAUTHORIZED",
                                      "message": "Assertion rejected",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "Federated login is not enabled on this cell",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "Not found",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503",
                    description = "Enabled but the middleware's public key is not provisioned, or the replay "
                            + "guard could not be consulted — retry later",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "503 SERVICE_UNAVAILABLE",
                                      "message": "Federated login is not provisioned on this cell",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<AuthResponseDTO>> exchange(
            HttpServletRequest httpRequest,
            @Valid @RequestBody com.innbucks.userservice.dto.FederatedExchangeRequestDTO request,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId) {
        log.info("Federated exchange hasDeviceId={}", deviceId != null && !deviceId.isBlank());
        AuthResponseDTO response = federatedLoginService.exchange(
                request.getAssertion(), deviceId, auditContext(httpRequest));
        log.info("Federated login successful roles={}", response.getRoles());
        return ResponseEntity.ok(ApiResult.ok("Login successful", response));
    }

    @PostMapping("/forgot-password")
    @SecurityRequirements()
    @Operation(summary = "Start a password reset (send OTP by phone or email)",
            description = """
                    Sends a 6-digit password-reset code so the owner can set a new password via
                    `POST /auth/reset-password`. Identify the account by EITHER `phoneNumber` OR `email`;
                    the code is delivered on the matching channel — SMS (WhatsApp fallback) for a phone,
                    email for an email. If both are supplied, email is used.

                    **Always returns 200** with the same message whether or not the account exists — this is
                    deliberate, so the endpoint can't be used to discover which numbers/emails have accounts.
                    A code is actually sent only when the identifier belongs to an existing user. Every request
                    spends the identifier's allowance whether or not a code was sent, so the 429 below comes
                    for any identifier, account or not, and the message leaves after the answer (a code that
                    has not arrived within a minute or two can be asked for again).

                    **Staff reset by email only.** For an account holding a staff role (a platform staff
                    built-in such as `PRODUCT_MANAGER` or `CALL_CENTER_AGENT`, or any role holding a
                    platform-wide permission) a request by `phoneNumber` sends nothing — same 200. A phone
                    on a staff account is a takeover path (a SIM swap, or a number left on a legacy
                    account), so the console's reset screen should ask staff for their email. The same
                    holds for any account with a staff profile, and an INVITED staff account (invite not
                    yet redeemed) is sent nothing by ANY identifier — it sets its first password through
                    the invite link.

                    **Rate limit:** shares the OTP quota — at most 3 requests per identifier per 10-minute
                    window, then a 30-minute lockout (HTTP 429), and at most 20 in the 24 hours from the first
                    (HTTP 429 with the wait until those 24 hours end). By phone, the cell's hourly SMS ceiling
                    can also answer 429 (the wait until the hour ends). All of these count requests, not codes
                    sent, and answer the same for every identifier.
                    """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Request accepted (a code is sent only if the identifier is registered)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "If that account exists, a reset code has been sent.",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Neither phoneNumber nor email supplied",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "400 BAD_REQUEST",
                              "message": "Provide a phone number or email to reset your password",
                              "data": null
                            }
                            """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429",
                    description = "The identifier's quota or daily limit, or (by phone) the cell's hourly SMS "
                            + "ceiling: try again after the wait the message gives. The same for every identifier",
                    content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {
                              "code": "429 TOO_MANY_REQUESTS",
                              "message": "Too many OTP requests. Try again in 30 minute(s).",
                              "data": null
                            }
                            """)))
    })
    public ResponseEntity<ApiResult<Void>> forgotPassword(@Valid @RequestBody ForgotPasswordRequestDTO request) {
        log.info("Forgot-password request via={}",
                request.getEmail() != null && !request.getEmail().isBlank() ? "email" : "phone");
        try {
            passwordResetService.requestReset(request.getPhoneNumber(), request.getEmail());
        } catch (OtpService.OtpRateLimitException e) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(ApiResult.error(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
        }
        // Same response regardless of whether the account exists (anti-enumeration).
        return ResponseEntity.ok(ApiResult.ok("If that account exists, a reset code has been sent.", null));
    }

    @PostMapping("/reset-password")
    @SecurityRequirements()
    @Operation(summary = "Complete a password reset (verify OTP + set new password)",
            description = """
                    Verifies the reset OTP from `POST /auth/forgot-password` and sets the new password. The
                    new password is entered twice (`newPassword` + `confirmPassword`); they must match.

                    On success the account is cleaned up for a fresh login: every refresh token is revoked,
                    `token_version` is bumped (so any stray JWT is rejected fleet-wide), and any failed-login
                    lockout is cleared. The FE should send the user to the login screen with the new password.

                    The confirm-match is checked BEFORE the OTP is consumed, so a typo in `confirmPassword`
                    lets the user retry with the same code.

                    **Staff reset by email only:** by `phoneNumber`, an account holding a staff role (or a
                    staff profile) always gets `400 Invalid or expired code`, whatever code is sent; an
                    INVITED staff account gets the same answer by ANY identifier.
                    """)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "Password reset",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Password reset. Please log in with your new password.",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "Passwords don't match, OTP invalid/expired, or validation failure",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Mismatch", value = """
                                            { "code": "400 BAD_REQUEST", "message": "Passwords do not match", "data": null }"""),
                                    @ExampleObject(name = "Bad code", value = """
                                            { "code": "400 BAD_REQUEST", "message": "Invalid or expired code", "data": null }""")
                            }))
    })
    public ResponseEntity<ApiResult<Void>> resetPassword(HttpServletRequest httpRequest,
                                                         @Valid @RequestBody ResetPasswordRequestDTO request) {
        log.info("Reset-password attempt via={}",
                request.getEmail() != null && !request.getEmail().isBlank() ? "email" : "phone");
        passwordResetService.resetPassword(request.getPhoneNumber(), request.getEmail(), request.getOtp(),
                request.getNewPassword(), request.getConfirmPassword(), auditContext(httpRequest));
        return ResponseEntity.ok(ApiResult.ok("Password reset. Please log in with your new password.", null));
    }
}
