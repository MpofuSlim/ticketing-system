package com.innbucks.userservice.controller;

import com.innbucks.userservice.security.PermissionCatalog;
import com.innbucks.userservice.dto.ApiResult;
import com.innbucks.userservice.dto.BulkShopUserResultDTO;
import com.innbucks.userservice.dto.CreateShopAdminDTO;
import com.innbucks.userservice.dto.CreateShopUserDTO;
import com.innbucks.userservice.dto.UserResponseDTO;
import com.innbucks.userservice.security.ClientAddress;
import com.innbucks.userservice.service.AuditContext;
import com.innbucks.userservice.service.ShopStaffService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Onboarding endpoints for shop staff. Both creation paths live in user-service
 * (identity is owned here), but the shop they're attached to is a loyalty-service
 * entity referenced by UUID.
 */
@RestController
@RequestMapping("/admin/shop-staff")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Shop Staff",
     description = "Onboard SHOP_ADMINs (by a MERCHANT_ADMIN) and SHOP_USERs (by a SHOP_ADMIN). " +
                   "Hierarchy: Tenant -> Merchant -> Shop -> staff. Each shop staff member is " +
                   "stamped with loyaltyShopId and loyaltyMerchantId so their JWT carries both " +
                   "claims at every login.")
@SecurityRequirement(name = "bearerAuth")
public class ShopStaffController {

    private final ShopStaffService shopStaffService;

    @PostMapping("/admins")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.SHOP_ADMINS_WRITE + "')")
    @Operation(
            summary = "Onboard a SHOP_ADMIN under one of your shops",
            description = "Creates a new SHOP_ADMIN user attached to the supplied shopId. The shop " +
                          "is resolved via loyalty-service and must belong to a merchant the caller's " +
                          "session ORGANIZATION owns (the caller must be its OWNER or ADMIN; a " +
                          "merchant stamped on the caller's own account as shop staff never counts). " +
                          "SUPER_ADMIN may name any shop. The new " +
                          "user is created with a randomly-generated one-time temporary password, " +
                          "delivered to them over email/SMS — they must rotate it via " +
                          "POST /auth/change-password on first login. " +
                          "Requires **MERCHANT_ADMIN** role."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201", description = "Shop admin created",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Shop admin created",
                                      "data": {
                                        "id": 73,
                                        "firstName": "Tendai",
                                        "middleName": "M",
                                        "lastName": "Moyo",
                                        "email": "tendai@pizza-avondale.co.zw",
                                        "phoneNumber": "+263771234567",
                                        "roles": ["SHOP_ADMIN"],
                                        "defaultServices": ["loyalty"],
                                        "active": true,
                                        "createdAt": "2026-05-11T10:15:00",
                                        "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400", description = "Validation failed, email/phone already registered, shop not found, or an InnBucks staff address",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Rejected", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Shop not found in loyalty-service",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "An InnBucks staff address", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "InnBucks staff addresses can't be used here. Your administrator will invite you.",
                                      "data": { "errorCode": "email_domain_reserved", "field": "email" }
                                    }
                                    """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Shop belongs to a different merchant, or caller is not a MERCHANT_ADMIN",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "403 FORBIDDEN",
                                      "message": "Shop does not belong to your merchant",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<UserResponseDTO>> createShopAdmin(@Valid @RequestBody CreateShopAdminDTO req) {
        UserResponseDTO data = shopStaffService.createShopAdmin(req);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Shop admin created", data));
    }

    @PostMapping("/users")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.SHOP_USERS_WRITE + "')")
    @Operation(
            summary = "Onboard a SHOP_USER at your shop",
            description = "Creates a new SHOP_USER (cashier / operator) attached to the caller's " +
                          "shop. The new user's loyaltyShopId and loyaltyMerchantId are copied from " +
                          "the caller's User row — a SHOP_ADMIN can only create staff for their own " +
                          "shop. The new user is created with a randomly-generated one-time temporary " +
                          "password, delivered to them over email/SMS — they must rotate it via " +
                          "POST /auth/change-password on first login. " +
                          "Requires **SHOP_ADMIN** role."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201", description = "Shop user created",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Shop user created",
                                      "data": {
                                        "id": 74,
                                        "firstName": "Rufaro",
                                        "middleName": "T",
                                        "lastName": "Ncube",
                                        "email": "rufaro@pizza-avondale.co.zw",
                                        "phoneNumber": "+263772345678",
                                        "roles": ["SHOP_USER"],
                                        "defaultServices": ["loyalty"],
                                        "active": true,
                                        "createdAt": "2026-05-11T10:20:00",
                                        "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400", description = "Validation failed, email/phone already registered, caller has no shop scope, or an InnBucks staff address",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Rejected", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Email already registered",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "An InnBucks staff address", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "InnBucks staff addresses can't be used here. Your administrator will invite you.",
                                      "data": { "errorCode": "email_domain_reserved", "field": "email" }
                                    }
                                    """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Caller is not a SHOP_ADMIN",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "403 FORBIDDEN",
                                      "message": "Forbidden",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<UserResponseDTO>> createShopUser(@Valid @RequestBody CreateShopUserDTO req) {
        UserResponseDTO data = shopStaffService.createShopUser(req);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Shop user created", data));
    }

    @PostMapping(value = "/users/bulk", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('" + PermissionCatalog.SHOP_USERS_WRITE + "')")
    @Operation(
            summary = "Bulk-onboard SHOP_USERs from a CSV",
            description = "Batch version of `POST /admin/shop-staff/users`. Upload a CSV (multipart field " +
                          "`file`) with a header row and one SHOP_USER per line; every user is created at " +
                          "the caller's own shop (there is no per-row shopId, exactly like the single " +
                          "endpoint). Columns: `firstName,middleName,lastName,email,phoneNumber` — " +
                          "middleName optional; column order, casing and spacing are tolerated. " +
                          "Fetch a starter file from `GET /admin/shop-staff/users/bulk/template`.\n\n" +
                          "The import is **best-effort per row**: each row is created in its own " +
                          "transaction, so a duplicate email or invalid phone fails on its own and every " +
                          "good row still lands. The response reports each row's outcome (by file line) so " +
                          "you can fix and re-upload only the failures. Every created user gets a one-time " +
                          "temporary password delivered over email/SMS, exactly as the single-create path " +
                          "does. Max 1000 rows per upload. Requires **SHOP_ADMIN** role."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Import processed — see per-row results (some rows may have failed)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Bulk import processed",
                                      "data": {
                                        "total": 3,
                                        "created": 2,
                                        "failed": 1,
                                        "results": [
                                          { "line": 2, "email": "rufaro@pizza-avondale.co.zw", "status": "CREATED", "error": null },
                                          { "line": 3, "email": "tanaka@pizza-avondale.co.zw", "status": "CREATED", "error": null },
                                          { "line": 4, "email": "rufaro@pizza-avondale.co.zw", "status": "FAILED", "error": "Email already registered" }
                                        ]
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400", description = "Empty file, missing/blank header, no data rows, wrong columns, over the row limit, or the caller's SHOP_ADMIN account has no shop scope",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "CSV header must contain the columns: firstName, lastName, email, phoneNumber (middleName optional).",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Caller is not a SHOP_ADMIN",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "Only SHOP_ADMIN can create shop users", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<BulkShopUserResultDTO>> bulkCreateShopUsers(
            @RequestParam("file")
            @Schema(type = "string", format = "binary", description = "CSV file of shop users")
            MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No file uploaded, or the file is empty.");
        }
        String csv;
        try {
            csv = new String(file.getBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Could not read the uploaded file.");
        }
        BulkShopUserResultDTO data = shopStaffService.bulkImportShopUsersCsv(csv);
        return ResponseEntity.ok(ApiResult.ok("Bulk import processed", data));
    }

    @GetMapping(value = "/users/bulk/template", produces = "text/csv")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.SHOP_STAFF_READ + "')")
    @Operation(
            summary = "Download the bulk-import CSV template",
            description = "Returns a ready-to-fill CSV with the exact header the bulk import expects plus " +
                          "one example row, so the operator's file matches the parser. Serve it behind a " +
                          "'Download template' button on the bulk-upload screen."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
                    description = "CSV template",
                    content = @Content(mediaType = "text/csv",
                            examples = @ExampleObject(value =
                                    "firstName,middleName,lastName,email,phoneNumber\\n"
                                  + "Rufaro,T,Ncube,rufaro@pizza-avondale.co.zw,+263772345678\\n")))
    })
    public ResponseEntity<String> bulkTemplate() {
        String template = "firstName,middleName,lastName,email,phoneNumber\n"
                + "Rufaro,T,Ncube,rufaro@pizza-avondale.co.zw,+263772345678\n";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"shop-users-template.csv\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(template);
    }

    @GetMapping("/mine")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.SHOP_STAFF_READ + "')")
    @Operation(
            summary = "List the caller's shop staff",
            description = "Returns the shop staff the caller manages. For a **SHOP_ADMIN** this is " +
                          "every user (SHOP_ADMINs and SHOP_USERs) at their own shop. For a " +
                          "**MERCHANT_ADMIN** this is every SHOP_ADMIN and SHOP_USER across all shops " +
                          "of every merchant their session ORGANIZATION owns (they must run it: OWNER " +
                          "or ADMIN), so a merchant admin gets one 'my staff' view without needing a " +
                          "merchantId. An account that is also a SHOP_ADMIN gets its own shop's staff " +
                          "as well — never the rest of the merchant it works at."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Staff retrieved",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Shop staff retrieved",
                                      "data": [
                                        {
                                          "id": 73,
                                          "firstName": "Tendai",
                                          "middleName": "M",
                                          "lastName": "Moyo",
                                          "email": "tendai@pizza-avondale.co.zw",
                                          "phoneNumber": "+263771234567",
                                          "roles": ["SHOP_ADMIN"],
                                          "defaultServices": ["loyalty"],
                                          "active": true,
                                          "createdAt": "2026-05-11T10:15:00",
                                          "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                          "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                        },
                                        {
                                          "id": 74,
                                          "firstName": "Rufaro",
                                          "middleName": "T",
                                          "lastName": "Ncube",
                                          "email": "rufaro@pizza-avondale.co.zw",
                                          "phoneNumber": "+263772345678",
                                          "roles": ["SHOP_USER"],
                                          "defaultServices": ["loyalty"],
                                          "active": true,
                                          "createdAt": "2026-05-11T10:20:00",
                                          "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                          "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                        }
                                      ]
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400", description = "Caller is not scoped to a shop",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Caller is not scoped to a shop",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Caller is not a SHOP_ADMIN",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "403 FORBIDDEN",
                                      "message": "Forbidden",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<List<UserResponseDTO>>> listMyShopStaff() {
        List<UserResponseDTO> data = shopStaffService.listForCallerShop();
        return ResponseEntity.ok(ApiResult.ok("Shop staff retrieved", data));
    }

    @GetMapping("/by-merchant/{merchantId}")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.SHOP_STAFF_MERCHANT_READ + "')")
    @Operation(
            summary = "List every staff member under a merchant",
            description = "Returns every SHOP_ADMIN and SHOP_USER attached to any shop under the " +
                          "given merchant — the full headcount the MERCHANT_ADMIN oversees through " +
                          "their shop admins. E.g. as the MERCHANT_ADMIN for Zambezi, this returns " +
                          "every staff member at Zambezi Avondale, Zambezi Westgate, etc. in one " +
                          "call. Use /by-shop/{shopId} to drill into a single outlet."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Staff retrieved",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Shop staff retrieved",
                                      "data": [
                                        {
                                          "id": 73,
                                          "firstName": "Tendai",
                                          "middleName": "M",
                                          "lastName": "Moyo",
                                          "email": "tendai@pizza-avondale.co.zw",
                                          "phoneNumber": "+263771234567",
                                          "roles": ["SHOP_ADMIN"],
                                          "defaultServices": ["loyalty"],
                                          "active": true,
                                          "createdAt": "2026-05-11T10:15:00",
                                          "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                          "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                        },
                                        {
                                          "id": 74,
                                          "firstName": "Rufaro",
                                          "middleName": "T",
                                          "lastName": "Ncube",
                                          "email": "rufaro@pizza-avondale.co.zw",
                                          "phoneNumber": "+263772345678",
                                          "roles": ["SHOP_USER"],
                                          "defaultServices": ["loyalty"],
                                          "active": true,
                                          "createdAt": "2026-05-11T10:20:00",
                                          "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                          "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                        }
                                      ]
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Caller is not a MERCHANT_ADMIN, or the merchantId belongs to a different merchant",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "403 FORBIDDEN",
                                      "message": "Merchant does not belong to your account",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<List<UserResponseDTO>>> listMerchantStaff(@PathVariable UUID merchantId) {
        List<UserResponseDTO> data = shopStaffService.listForMerchant(merchantId);
        return ResponseEntity.ok(ApiResult.ok("Shop staff retrieved", data));
    }

    @GetMapping("/by-shop/{shopId}")
    @PreAuthorize("hasAnyAuthority('" + PermissionCatalog.SHOP_STAFF_MERCHANT_READ + "', '"
            + PermissionCatalog.SHOP_STAFF_READ + "')")
    @Operation(
            summary = "List staff at a given shop",
            description = "Returns every user attached to the supplied shop. A **MERCHANT_ADMIN** may " +
                          "read any shop of a merchant they administer (to audit who's on each shop " +
                          "floor); **SUPER_ADMIN** reads every shop. A **SHOP_ADMIN** may read only " +
                          "its OWN shop — the same list as `GET /admin/shop-staff/mine` — and any " +
                          "other shop, a sibling shop of the same merchant included, is a 403."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Staff retrieved",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Shop staff retrieved",
                                      "data": [
                                        {
                                          "id": 73,
                                          "firstName": "Tendai",
                                          "middleName": "M",
                                          "lastName": "Moyo",
                                          "email": "tendai@pizza-avondale.co.zw",
                                          "phoneNumber": "+263771234567",
                                          "roles": ["SHOP_ADMIN"],
                                          "defaultServices": ["loyalty"],
                                          "active": true,
                                          "createdAt": "2026-05-11T10:15:00",
                                          "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                          "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                        },
                                        {
                                          "id": 74,
                                          "firstName": "Rufaro",
                                          "middleName": "T",
                                          "lastName": "Ncube",
                                          "email": "rufaro@pizza-avondale.co.zw",
                                          "phoneNumber": "+263772345678",
                                          "roles": ["SHOP_USER"],
                                          "defaultServices": ["loyalty"],
                                          "active": true,
                                          "createdAt": "2026-05-11T10:20:00",
                                          "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                          "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                        }
                                      ]
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400", description = "Shop not found in loyalty-service (merchant admin / " +
                                                        "SUPER_ADMIN only — for a shop admin, any shop other than " +
                                                        "its own is a 403, whether or not it exists)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Shop not found in loyalty-service",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Shop belongs to a different merchant (merchant admin), " +
                                                        "is not the caller's own shop (shop admin), or the caller " +
                                                        "holds neither shop-staff permission",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Merchant admin: another merchant's shop", value = """
                                            {
                                              "code": "403 FORBIDDEN",
                                              "message": "Shop does not belong to your merchant",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Shop admin: not their own shop", value = """
                                            {
                                              "code": "403 FORBIDDEN",
                                              "message": "You can only view the staff of your own shop",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "No shop-staff permission", value = """
                                            {
                                              "code": "403 FORBIDDEN",
                                              "message": "Forbidden - insufficient role",
                                              "data": null
                                            }
                                            """)
                            }))
    })
    public ResponseEntity<ApiResult<List<UserResponseDTO>>> listShopStaff(@PathVariable UUID shopId) {
        List<UserResponseDTO> data = shopStaffService.listForShop(shopId);
        return ResponseEntity.ok(ApiResult.ok("Shop staff retrieved", data));
    }

    @PostMapping("/{userUuid}/reset-password")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.SHOP_STAFF_PASSWORD_RESET + "')")
    @Operation(
            summary = "Re-issue a shop-staff member's temporary password",
            description = "Mints a fresh temporary password for a shop-staff member (SHOP_ADMIN or " +
                          "SHOP_USER) and re-delivers it via email → SMS fallback. Use this when " +
                          "the original onboarding notification never reached them. " +
                          "Authorization is role-aware: a **SHOP_ADMIN** may reset SHOP_USERs at " +
                          "their own shop; a **MERCHANT_ADMIN** may reset both SHOP_ADMINs and " +
                          "SHOP_USERs at any merchant their session organization owns (they must be " +
                          "its OWNER or ADMIN). Only a plain shop-staff account can be reset here: " +
                          "one that also holds another role (e.g. MERCHANT_ADMIN of a business of " +
                          "its own) or belongs to any organization resets its own password through " +
                          "forgot-password. Cross-shop / cross-merchant targets, and those accounts, " +
                          "return 404 (we never disclose staff at other scopes). " +
                          "SUPER_ADMINs use the platform-wide " +
                          "`POST /admin/users/{id}/reset-temp-password` instead. " +
                          "The response NEVER contains the password — it travels only via the " +
                          "notification channels. Every session the account holds ends at once " +
                          "(it signs in again with the new password). A switched-off account is " +
                          "refused 409: switch it back on first, so its password never goes to " +
                          "someone it was switched off to stop."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Password reset and re-delivery dispatched",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Shop staff password reset",
                                      "data": {
                                        "id": 74,
                                        "userUuid": "7fa0d1c2-3456-789a-bcde-f0123456789a",
                                        "firstName": "Rufaro",
                                        "middleName": "T",
                                        "lastName": "Ncube",
                                        "email": "rufaro@pizza-avondale.co.zw",
                                        "phoneNumber": "+263772345678",
                                        "roles": ["SHOP_USER"],
                                        "defaultServices": ["loyalty"],
                                        "active": true,
                                        "createdAt": "2026-05-11T10:20:00",
                                        "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "No such staff member visible to this caller",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "404 NOT_FOUND", "message": "Staff member not found", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409", description = "The staff member is switched off",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "409 CONFLICT", "message": "This staff member is switched off. Switch them back on before resetting their password.", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Caller is not a SHOP_ADMIN or MERCHANT_ADMIN",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "Forbidden", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<UserResponseDTO>> resetShopStaffPassword(@PathVariable UUID userUuid) {
        UserResponseDTO data = shopStaffService.resetTemporaryPassword(userUuid);
        return ResponseEntity.ok(ApiResult.ok("Shop staff password reset", data));
    }

    private static final String LIFECYCLE_SCOPE =
            "Who may call it is the password reset's rule: a **SHOP_ADMIN** for SHOP_USERs at their own " +
            "shop; a **MERCHANT_ADMIN** (OWNER or ADMIN of the session organization) for SHOP_ADMINs and " +
            "SHOP_USERs of any merchant that organization owns; a **SUPER_ADMIN** for any. Only a plain " +
            "shop-staff account (no other role, no organization membership); any other target, and staff " +
            "outside the caller's scope, are 404. Same permission as the reset " +
            "(`shop-staff:password:reset`). Recorded on the audit chain; if the record cannot be written " +
            "nothing changes and the answer is 503 `audit_unavailable`.";

    @PostMapping("/{userUuid}/deactivate")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.SHOP_STAFF_PASSWORD_RESET + "')")
    @Operation(
            summary = "Switch a shop-staff member off (a dismissed cashier)",
            description = "Switches the account off and ends every session it holds at once: the till, " +
                          "the app and any refresh token stop working on their next call, and its " +
                          "password no longer signs in. Nothing is deleted: sales and points the " +
                          "person posted stay under their name. Calling it again on an account that " +
                          "is already off changes nothing and answers 200. No message is sent to the " +
                          "person. " + LIFECYCLE_SCOPE
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Switched off; every session ended",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Shop staff member switched off",
                                      "data": {
                                        "id": 74,
                                        "userUuid": "7fa0d1c2-3456-789a-bcde-f0123456789a",
                                        "firstName": "Rufaro",
                                        "middleName": "T",
                                        "lastName": "Ncube",
                                        "email": "rufaro@pizza-avondale.co.zw",
                                        "phoneNumber": "+263772345678",
                                        "roles": ["SHOP_USER"],
                                        "defaultServices": ["loyalty"],
                                        "active": false,
                                        "createdAt": "2026-05-11T10:20:00",
                                        "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "No such staff member visible to this caller",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "404 NOT_FOUND", "message": "Staff member not found", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503", description = "The audit record could not be written; nothing changed",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "503 SERVICE_UNAVAILABLE",
                                      "message": "We couldn't record this change, so it wasn't made. Try again.",
                                      "data": { "errorCode": "audit_unavailable" }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Caller lacks shop-staff:password:reset",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "Forbidden", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<UserResponseDTO>> deactivateShopStaff(@PathVariable UUID userUuid,
                                                                          HttpServletRequest request) {
        UserResponseDTO data = shopStaffService.deactivate(userUuid, auditContext(request));
        return ResponseEntity.ok(ApiResult.ok("Shop staff member switched off", data));
    }

    @PostMapping("/{userUuid}/reactivate")
    @PreAuthorize("hasAuthority('" + PermissionCatalog.SHOP_STAFF_PASSWORD_RESET + "')")
    @Operation(
            summary = "Switch a shop-staff member back on",
            description = "Switches the account back on. Nothing from before it was switched off comes " +
                          "back (sessions, remembered devices, reset codes); the person signs in again " +
                          "with their password. To give them a new password, call " +
                          "`POST /admin/shop-staff/{userUuid}/reset-password` after this. Calling it on " +
                          "an account that is already on changes nothing and answers 200. " + LIFECYCLE_SCOPE
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Switched back on",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Shop staff member switched back on",
                                      "data": {
                                        "id": 74,
                                        "userUuid": "7fa0d1c2-3456-789a-bcde-f0123456789a",
                                        "firstName": "Rufaro",
                                        "middleName": "T",
                                        "lastName": "Ncube",
                                        "email": "rufaro@pizza-avondale.co.zw",
                                        "phoneNumber": "+263772345678",
                                        "roles": ["SHOP_USER"],
                                        "defaultServices": ["loyalty"],
                                        "active": true,
                                        "createdAt": "2026-05-11T10:20:00",
                                        "loyaltyMerchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "loyaltyShopId": "11111111-aaaa-bbbb-cccc-222222222222"
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "No such staff member visible to this caller",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "404 NOT_FOUND", "message": "Staff member not found", "data": null }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503", description = "The audit record could not be written; nothing changed",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "503 SERVICE_UNAVAILABLE",
                                      "message": "We couldn't record this change, so it wasn't made. Try again.",
                                      "data": { "errorCode": "audit_unavailable" }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Caller lacks shop-staff:password:reset",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    { "code": "403 FORBIDDEN", "message": "Forbidden", "data": null }
                                    """)))
    })
    public ResponseEntity<ApiResult<UserResponseDTO>> reactivateShopStaff(@PathVariable UUID userUuid,
                                                                          HttpServletRequest request) {
        UserResponseDTO data = shopStaffService.reactivate(userUuid, auditContext(request));
        return ResponseEntity.ok(ApiResult.ok("Shop staff member switched back on", data));
    }

    private static AuditContext auditContext(HttpServletRequest request) {
        return new AuditContext(ClientAddress.forAudit(request), request.getHeader("User-Agent"));
    }
}
