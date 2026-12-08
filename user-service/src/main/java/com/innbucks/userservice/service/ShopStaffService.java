package com.innbucks.userservice.service;

import com.innbucks.userservice.dto.BulkShopUserResultDTO;
import com.innbucks.userservice.dto.CreateShopAdminDTO;
import com.innbucks.userservice.dto.CreateShopUserDTO;
import com.innbucks.userservice.dto.UserResponseDTO;
import com.innbucks.userservice.util.CsvParser;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.event.CredentialDeliveryRequested;
import com.innbucks.userservice.entity.OrganizationMember;
import com.innbucks.userservice.integration.LoyaltyServiceClient;
import com.innbucks.userservice.repository.OrganizationMemberRepository;
import com.innbucks.userservice.repository.UserRepository;
import com.innbucks.userservice.util.BootstrapAdminEmail;
import com.innbucks.userservice.util.HtmlSanitizer;
import com.innbucks.userservice.util.MsisdnValidator;
import com.innbucks.userservice.security.AuthenticatedCaller;
import com.innbucks.userservice.security.PermissionCatalog;
import com.innbucks.userservice.util.TemporaryPasswordGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Onboards shop staff. Two creation paths:
 *
 * <ul>
 *   <li><b>SHOP_ADMIN</b> by a MERCHANT_ADMIN — caller supplies the target shopId in the body.
 *       The shop is resolved via loyalty-service to pick up its merchantId, which MUST be one of
 *       the merchants the caller's session organization owns (a MERCHANT_ADMIN can only
 *       provision staff into their own business's shops); the merchantId is then stamped on
 *       the new SHOP_ADMIN.</li>
 *   <li><b>SHOP_USER</b> by a SHOP_ADMIN — shopId is pulled from the caller's User row, never
 *       from the body, so a SHOP_ADMIN can only create staff for their own shop.</li>
 * </ul>
 *
 * Both flows stamp the new user with {@code loyaltyMerchantId} and {@code loyaltyShopId} so
 * AuthService can emit those JWT claims at the new user's first login without any cross-service
 * call.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ShopStaffService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final LoyaltyServiceClient loyaltyServiceClient;
    private final ApplicationEventPublisher eventPublisher;
    /** Bean validator, used to run the {@code CreateShopUserDTO} constraints on each
     *  CSV row exactly as {@code @Valid} would on the single-create body. */
    private final jakarta.validation.Validator validator;
    /** Self reference resolved through the Spring proxy, so a per-row
     *  {@link #createShopUser} call in {@link #bulkImportShopUsersCsv} crosses the
     *  proxy and gets its OWN transaction — one bad row rolls back alone. A direct
     *  {@code this.createShopUser(...)} would bypass the proxy and share (and
     *  poison) a single transaction. */
    private final org.springframework.beans.factory.ObjectProvider<ShopStaffService> self;
    /** Whether the caller RUNS the organization their session acts for — the
     *  gate on which loyalty merchants' staff they may manage. */
    private final OrganizationMemberRepository organizationMembers;
    /** Staff addresses are reserved (V44): shop staff are never created at one. */
    private final StaffEligibility staffEligibility;

    /** Upper bound on rows per bulk upload — a guard rail on an unbounded import,
     *  not a product limit; split larger files. */
    static final int MAX_BULK_ROWS = 1000;

    /** Deployment country pin (ISO 3166-1 alpha-2). Shop staff are anchored
     *  to this cell — home_country is the deployment country, not derived
     *  from the staff member's MSISDN. Set via INNBUCKS_COUNTRY env var. */
    @Value("${innbucks.country:ZW}")
    private String deploymentCountry = "ZW";

    /** The platform admin address this service must never create an account at. */
    @Value(BootstrapAdminEmail.PROPERTY)
    private String bootstrapAdminEmail = BootstrapAdminEmail.DEFAULT_ADDRESS;

    @Transactional
    public UserResponseDTO createShopAdmin(CreateShopAdminDTO req) {
        User caller = requireCaller();
        // NOTE (V35): this service-layer check still requires the BUILT-IN role,
        // while the controller now gates on a permission. So a custom role
        // granted that permission passes @PreAuthorize and is refused here.
        //
        // That is deliberate for now, not an oversight: these handlers derive
        // the caller's merchant/shop scope from the role they hold, so granting
        // the permission alone would produce a caller with no scope to act
        // within. Making them role-agnostic means moving scope onto the account
        // (or the permission), which is a design change of its own rather than a
        // rename — tracked as follow-up work, and called out in the PR so nobody
        // reads the permission as usable by a custom role yet.
        if (!caller.hasRole(User.Role.MERCHANT_ADMIN) && !isPlatformOwner(caller)) {
            throw forbidden("Only MERCHANT_ADMIN can create shop admins");
        }
        var shop = loyaltyServiceClient.findShop(req.getShopId())
                .orElseThrow(() -> badRequest("Shop not found in loyalty-service"));
        if (shop.merchantId() == null || shop.merchantId().isBlank()) {
            throw badRequest("Shop has no merchant binding");
        }
        UUID merchantId = UUID.fromString(shop.merchantId());
        // Scope to the caller's own merchant: a MERCHANT_ADMIN must not be able
        // to provision a SHOP_ADMIN into another merchant's shop (cross-tenant
        // privilege escalation) -> 403 "Shop does not belong to your merchant".
        // SUPER_ADMIN acts for every merchant; the merchant still comes from the
        // shop, never from the caller.
        if (!isPlatformOwner(caller)) {
            requireCallerOwnsShop(caller, shop.merchantId());
        }

        String tempPassword = TemporaryPasswordGenerator.generate();
        User staff = buildStaff(req.getFirstName(), req.getMiddleName(), req.getLastName(),
                req.getEmail(), req.getPhoneNumber(),
                User.Role.SHOP_ADMIN, merchantId, req.getShopId(), tempPassword);
        userRepository.save(staff);
        log.info("Created SHOP_ADMIN userId={} email={} shopId={} merchantId={} by={}",
                staff.getId(), staff.getEmail(), req.getShopId(), merchantId, caller.getEmail());
        // Deliver credentials OFF the request thread (email -> SMS -> WhatsApp,
        // best-effort, AFTER_COMMIT) via the same pipeline UserAdminService uses.
        // The old inline send blocked the response on the notification gateway
        // (~30s email read timeout), so a slow/hung gateway timed out the client
        // even though the account had already committed.
        eventPublisher.publishEvent(new CredentialDeliveryRequested(
                staff.getId(), staff.getFirstName(), staff.getEmail(), staff.getPhoneNumber(),
                tempPassword, CredentialDeliveryRequested.Reason.ONBOARDING));
        return UserResponseDTO.from(staff);
    }

    @Transactional
    public UserResponseDTO createShopUser(CreateShopUserDTO req) {
        User caller = requireCaller();
        if (!caller.hasRole(User.Role.SHOP_ADMIN)) {
            throw forbidden("Only SHOP_ADMIN can create shop users");
        }
        UUID callerShopId = caller.getLoyaltyShopId();
        UUID callerMerchantId = caller.getLoyaltyMerchantId();
        if (callerShopId == null || callerMerchantId == null) {
            throw badRequest("Your SHOP_ADMIN account is missing shop scope; contact a merchant admin");
        }

        String tempPassword = TemporaryPasswordGenerator.generate();
        User staff = buildStaff(req.getFirstName(), req.getMiddleName(), req.getLastName(),
                req.getEmail(), req.getPhoneNumber(),
                User.Role.SHOP_USER, callerMerchantId, callerShopId, tempPassword);
        userRepository.save(staff);
        log.info("Created SHOP_USER userId={} email={} shopId={} by={}",
                staff.getId(), staff.getEmail(), callerShopId, caller.getEmail());
        eventPublisher.publishEvent(new CredentialDeliveryRequested(
                staff.getId(), staff.getFirstName(), staff.getEmail(), staff.getPhoneNumber(),
                tempPassword, CredentialDeliveryRequested.Reason.ONBOARDING));
        return UserResponseDTO.from(staff);
    }

    /**
     * Bulk-onboard SHOP_USERs from a CSV, as a batch version of
     * {@link #createShopUser}. Every user is created at the caller's own shop —
     * there is no per-row shopId, exactly like the single endpoint — so the CSV
     * carries only the person: {@code firstName,middleName,lastName,email,phoneNumber}
     * (middleName optional; column order/casing/spacing are tolerated).
     *
     * <p><b>Deliberately NOT {@code @Transactional}.</b> Each row is created via
     * {@link #createShopUser} through the Spring proxy ({@link #self}), so it gets
     * its own transaction: a duplicate email or bad phone rolls back that one row
     * and the rest still commit. Wrapping the whole import in one transaction
     * would let a single bad row discard an otherwise-good file — the wrong
     * behaviour for an import an operator will iterate on.
     *
     * <p>Caller eligibility (must be a SHOP_ADMIN with shop scope) is checked once
     * up front so an ineligible caller gets one clean 403/400 rather than the same
     * error repeated on every row.
     */
    public BulkShopUserResultDTO bulkImportShopUsersCsv(String csv) {
        User caller = requireCaller();
        if (!caller.hasRole(User.Role.SHOP_ADMIN)) {
            throw forbidden("Only SHOP_ADMIN can create shop users");
        }
        if (caller.getLoyaltyShopId() == null || caller.getLoyaltyMerchantId() == null) {
            throw badRequest("Your SHOP_ADMIN account is missing shop scope; contact a merchant admin");
        }

        List<List<String>> rows = CsvParser.parse(csv);

        // First non-blank row is the header; remember its true file-line number so
        // data-row line numbers reported back match what the operator sees.
        List<String> header = null;
        int headerLineNo = 0;
        int lineNo = 0;
        for (List<String> row : rows) {
            lineNo++;
            if (!CsvParser.isBlank(row)) { header = row; headerLineNo = lineNo; break; }
        }
        if (header == null) {
            throw badRequest("CSV is empty — expected a header row (firstName,middleName,lastName,email,phoneNumber) "
                    + "and at least one data row.");
        }

        java.util.Map<String, Integer> col = new java.util.HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            col.putIfAbsent(normalizeHeader(header.get(i)), i);
        }
        // Resolve as primitive int (-1 = absent) so row access never unboxes a
        // nullable Integer. phoneNumber/middleName accept a short alias.
        int firstNameIdx = columnIndex(col, "firstname");
        int lastNameIdx = columnIndex(col, "lastname");
        int emailIdx = columnIndex(col, "email");
        int phoneIdx = columnIndex(col, "phonenumber", "phone");
        int middleNameIdx = columnIndex(col, "middlename", "middle"); // -1 when absent
        if (firstNameIdx < 0 || lastNameIdx < 0 || emailIdx < 0 || phoneIdx < 0) {
            throw badRequest("CSV header must contain the columns: firstName, lastName, email, phoneNumber "
                    + "(middleName optional).");
        }

        // Collect the data rows (skip blank lines) with their file-line numbers.
        // rows is 0-based, so the file line for index r is r + 1.
        record DataRow(int line, List<String> fields) {}
        List<DataRow> dataRows = new java.util.ArrayList<>();
        for (int r = headerLineNo; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (CsvParser.isBlank(row)) continue;
            dataRows.add(new DataRow(r + 1, row));
        }
        if (dataRows.isEmpty()) {
            throw badRequest("CSV has a header but no data rows.");
        }
        if (dataRows.size() > MAX_BULK_ROWS) {
            throw badRequest("CSV has " + dataRows.size() + " data rows; the maximum per upload is "
                    + MAX_BULK_ROWS + ". Split the file and upload in batches.");
        }

        List<BulkShopUserResultDTO.RowResult> results = new java.util.ArrayList<>(dataRows.size());
        int created = 0;
        int failed = 0;
        for (DataRow dr : dataRows) {
            String email = at(dr.fields(), emailIdx);
            CreateShopUserDTO dto = new CreateShopUserDTO();
            dto.setFirstName(at(dr.fields(), firstNameIdx));
            dto.setLastName(at(dr.fields(), lastNameIdx));
            dto.setEmail(email);
            dto.setPhoneNumber(at(dr.fields(), phoneIdx));
            String middle = at(dr.fields(), middleNameIdx); // "" when absent (-1) or blank
            dto.setMiddleName(middle.isBlank() ? null : middle);

            // Run the SAME bean constraints @Valid enforces on the single-create body.
            var violations = validator.validate(dto);
            if (!violations.isEmpty()) {
                results.add(BulkShopUserResultDTO.RowResult.failed(dr.line(), email, joinViolations(violations)));
                failed++;
                continue;
            }
            try {
                // Through the proxy → its own transaction; a failure here rolls
                // back only this row. Re-checks caller scope (harmless, already
                // validated above).
                self.getObject().createShopUser(dto);
                results.add(BulkShopUserResultDTO.RowResult.created(dr.line(), email));
                created++;
            } catch (ResponseStatusException e) {
                results.add(BulkShopUserResultDTO.RowResult.failed(dr.line(), email,
                        e.getReason() == null ? "Rejected" : e.getReason()));
                failed++;
            } catch (com.innbucks.userservice.exception.StaffPolicyException e) {
                // A typed refusal (V44 — e.g. a staff-domain address, 400
                // email_domain_reserved): its message is written for the client,
                // so the row reports it rather than "Unexpected error".
                results.add(BulkShopUserResultDTO.RowResult.failed(dr.line(), email, e.getMessage()));
                failed++;
            } catch (RuntimeException e) {
                log.warn("Bulk shop-user import row {} failed unexpectedly: {}", dr.line(), e.toString());
                results.add(BulkShopUserResultDTO.RowResult.failed(dr.line(), email,
                        "Unexpected error creating this user"));
                failed++;
            }
        }
        log.info("Bulk shop-user import by={} total={} created={} failed={}",
                caller.getEmail(), dataRows.size(), created, failed);
        return new BulkShopUserResultDTO(dataRows.size(), created, failed, results);
    }

    /** Header name → canonical key: lower-cased, spaces/underscores removed, so
     *  "First Name", "first_name" and "firstName" all map to "firstname". */
    private static String normalizeHeader(String h) {
        return h == null ? "" : h.trim().toLowerCase().replaceAll("[\\s_]", "");
    }

    /** First present column index among the given normalized names, or -1 when
     *  none is in the header. Primitive return so row access never unboxes a
     *  nullable Integer. */
    private static int columnIndex(java.util.Map<String, Integer> col, String... names) {
        for (String name : names) {
            Integer i = col.get(name);
            if (i != null) return i;
        }
        return -1;
    }

    /** Field at an index, trimmed; empty when the row is short (ragged CSV). */
    private static String at(List<String> row, int idx) {
        if (idx < 0 || idx >= row.size()) return "";
        String v = row.get(idx);
        return v == null ? "" : v.trim();
    }

    private static String joinViolations(java.util.Set<? extends jakarta.validation.ConstraintViolation<?>> violations) {
        return violations.stream()
                .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                .sorted()
                .collect(java.util.stream.Collectors.joining("; "));
    }

    @Transactional(readOnly = true)
    public List<UserResponseDTO> listForCallerShop() {
        User caller = requireCaller();
        // MERCHANT_ADMIN: "my staff" spans every shop under every merchant their
        // organization owns. Their JWT/row carries no shop (or merchant) scope, so
        // resolve the organization's merchants from loyalty-service and return the
        // full headcount across them. Empty set => they own nothing yet => empty list.
        if (caller.hasRole(User.Role.MERCHANT_ADMIN)) {
            java.util.Set<UUID> merchantIds = resolveCallerMerchantIds(caller);
            java.util.stream.Stream<User> staff = merchantIds.stream()
                    .flatMap(mid -> userRepository.findByLoyaltyMerchantId(mid).stream());
            // An account that is ALSO a shop admin somewhere keeps that shop's
            // view — its own shop, never the rest of its employer's merchant.
            if (caller.hasRole(User.Role.SHOP_ADMIN) && caller.getLoyaltyShopId() != null) {
                staff = java.util.stream.Stream.concat(staff,
                        userRepository.findByLoyaltyShopId(caller.getLoyaltyShopId()).stream());
            }
            java.util.Set<Object> seen = new java.util.HashSet<>();
            return staff
                    .filter(u -> seen.add(u.getUserUuid() != null ? u.getUserUuid() : u.getId()))
                    .map(UserResponseDTO::from)
                    .toList();
        }
        // SUPER_ADMIN has no shop or organization of its own; "its" staff is
        // every shop's staff.
        if (isPlatformOwner(caller)) {
            return userRepository.findByAnyRole(
                            User.roleNames(User.Role.SHOP_ADMIN, User.Role.SHOP_USER)).stream()
                    .map(UserResponseDTO::from)
                    .toList();
        }
        // SHOP_ADMIN (and any other shop-scoped caller): staff at their own shop.
        UUID shopId = caller.getLoyaltyShopId();
        if (shopId == null) {
            throw badRequest("Caller is not scoped to a shop");
        }
        return userRepository.findByLoyaltyShopId(shopId).stream()
                .map(UserResponseDTO::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<UserResponseDTO> listForShop(UUID shopId) {
        User caller = requireCaller();
        boolean merchantWide = readsMerchantWide(caller);
        // The caller's OWN shop: a shop-scoped caller (SHOP_ADMIN), or an account
        // that is a shop admin there AND a merchant admin of its own business.
        // No loyalty lookup is needed — the shop is the caller's own.
        UUID ownShop = caller.getLoyaltyShopId();
        if (ownShop != null && ownShop.equals(shopId)
                && (!merchantWide || caller.hasRole(User.Role.SHOP_ADMIN))) {
            return userRepository.findByLoyaltyShopId(shopId).stream()
                    .map(UserResponseDTO::from)
                    .toList();
        }
        // A shop-scoped caller reads its own shop and nothing else; a shop that
        // is not theirs is the same 403 whether or not it exists.
        if (!merchantWide) {
            throw forbidden("You can only view the staff of your own shop");
        }
        // Scope to the caller's own merchant: a MERCHANT_ADMIN may only list the
        // staff of shops belonging to THEIR merchant. Resolve the shop, then
        // require its merchant to match the caller's — 403 otherwise (closes the
        // cross-merchant staff-PII leak). SUPER_ADMIN reads every shop.
        var shop = loyaltyServiceClient.findShop(shopId)
                .orElseThrow(() -> badRequest("Shop not found in loyalty-service"));
        if (!isPlatformOwner(caller)) {
            requireCallerOwnsShop(caller, shop.merchantId());
        }
        return userRepository.findByLoyaltyShopId(shopId).stream()
                .map(UserResponseDTO::from)
                .toList();
    }

    /**
     * Returns every SHOP_ADMIN and SHOP_USER under the given merchant — i.e. the
     * full headcount across all shops belonging to that merchant. Used by the
     * MERCHANT_ADMIN dashboard so they can oversee every staff member their shop
     * admins manage in one call.
     */
    @Transactional(readOnly = true)
    public List<UserResponseDTO> listForMerchant(UUID merchantId) {
        User caller = requireCaller();
        // Scope to the caller's own merchant(s): a MERCHANT_ADMIN may only list
        // the headcount of a merchant THEY administer, not enumerate any
        // merchant's staff PII by id -> 403 for a merchant they don't own.
        // SUPER_ADMIN reads every merchant.
        if (!isPlatformOwner(caller) && !resolveCallerMerchantIds(caller).contains(merchantId)) {
            throw forbidden("Merchant does not belong to your account");
        }
        return userRepository.findByLoyaltyMerchantId(merchantId).stream()
                .map(UserResponseDTO::from)
                .toList();
    }

    /**
     * Re-issues a temp password for a shop-staff member and re-delivers it via
     * the same email → SMS pipeline used at onboarding. Use case: the original
     * onboarding notification never reached them and they can't log in.
     *
     * <p>Authorization is role-aware to mirror the creation hierarchy:
     * <ul>
     *   <li>A {@link User.Role#SHOP_ADMIN} may reset a {@link User.Role#SHOP_USER}
     *       at <b>their own shop</b> (matching {@code loyaltyShopId}).</li>
     *   <li>A {@link User.Role#MERCHANT_ADMIN} may reset either a SHOP_ADMIN or a
     *       SHOP_USER of any merchant <b>their session organization owns</b> — never
     *       by the caller's own row-stamped {@code loyaltyMerchantId}.</li>
     * </ul>
     *
     * <p>Out-of-scope targets return 404 (don't disclose existence of staff at
     * other shops / merchants). SUPER_ADMIN intentionally is NOT routed through
     * here — they use {@code POST /admin/users/{id}/reset-temp-password} which
     * handles every user type uniformly.
     *
     * <p>Sets {@code mustChangePassword=true} and ends every session the account
     * holds (FC-86, {@link AccountSessionRevoker#signOutEverywhere}): a reset
     * used to leave the old password's sessions alive, so a dismissed cashier
     * kept signing in on the till while the new password went out. A switched-off
     * account (see {@link #deactivate}) is refused {@code 409}: its password
     * would go to the person it was switched off to stop. Best-effort delivery:
     * the password rotation commits even if email and SMS both fail (re-run the
     * reset to retry notification).
     */
    @Transactional
    public UserResponseDTO resetTemporaryPassword(UUID userUuid) {
        User caller = requireCaller();
        User target = userRepository.findByUserUuid(userUuid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff member not found"));
        if (!callerMayResetTarget(caller, target)) {
            // 404 not 403: an account outside the caller's scope is reported as missing.
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff member not found");
        }

        if (!target.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This staff member is switched off. Switch them back on before resetting their password.");
        }

        String tempPassword = TemporaryPasswordGenerator.generate();
        target.setPassword(passwordEncoder.encode(tempPassword));
        target.setMustChangePassword(true);
        userRepository.save(target);
        requireLifecycle();
        accountSessionRevoker.signOutEverywhere(target, "shop_staff_password_reset");
        log.info("Reset shop-staff temp password targetUserUuid={} targetRole={} by={}",
                target.getUserUuid(),
                target.hasRole(User.Role.SHOP_ADMIN) ? "SHOP_ADMIN" : "SHOP_USER",
                caller.getEmail());

        // Off-thread delivery (same event pipeline as onboarding) so a hung
        // gateway can't stall the reset response after the password is rotated.
        eventPublisher.publishEvent(new CredentialDeliveryRequested(
                target.getId(), target.getFirstName(), target.getEmail(), target.getPhoneNumber(),
                tempPassword, CredentialDeliveryRequested.Reason.RESET));
        return UserResponseDTO.from(target);
    }

    /**
     * Switches a shop-staff member off and ends every session they hold, at once
     * (FC-86): the merchant's answer to a dismissed cashier. Same scope as the
     * password reset ({@link #callerMayManageTarget}), plus SUPER_ADMIN. In one
     * transaction: lock the account row, check, {@code active = false} and a
     * {@code token_version} bump in one statement, every refresh family revoked,
     * device trust and live reset codes cleared
     * ({@link AccountSessionRevoker#revokeAll}), then the REQUIRED audit
     * {@code SHOP_STAFF_DEACTIVATED} as the last statement (503
     * {@code audit_unavailable} rolls it all back). Already off: answered as it
     * is, nothing written.
     */
    @Transactional
    public UserResponseDTO deactivate(UUID userUuid, AuditContext auditContext) {
        User caller = requireCaller();
        User target = lockManageableTarget(caller, userUuid);
        if (!target.isActive()) {
            return UserResponseDTO.from(target);
        }
        requireLifecycle();
        AccountSessionRevoker.Revocation revocation =
                accountSessionRevoker.revokeAll(target, "shop_staff_deactivated");
        userRepository.save(target);
        userRepository.flush();
        log.info("Shop staff switched off targetUserUuid={} by={}", target.getUserUuid(), caller.getEmail());
        auditLifecycle(AuditEventType.SHOP_STAFF_DEACTIVATED, caller, target, revocation, auditContext);
        return UserResponseDTO.from(target);
    }

    /**
     * Switches a shop-staff member back on (FC-86). Sweeps the account first
     * ({@link AccountSessionRevoker#sweepOnReactivation}: bump, refresh families,
     * device trust, reset codes), so nothing from before the dismissal comes
     * back. The password is NOT changed: to hand out a new one, reset it after.
     * REQUIRED audit {@code SHOP_STAFF_REACTIVATED}. Already on: answered as it
     * is, nothing written.
     */
    @Transactional
    public UserResponseDTO reactivate(UUID userUuid, AuditContext auditContext) {
        User caller = requireCaller();
        User target = lockManageableTarget(caller, userUuid);
        if (target.isActive()) {
            return UserResponseDTO.from(target);
        }
        requireLifecycle();
        AccountSessionRevoker.Revocation revocation = accountSessionRevoker.sweepOnReactivation(target);
        target.setActive(true);
        userRepository.save(target);
        userRepository.flush();
        log.info("Shop staff switched back on targetUserUuid={} by={}", target.getUserUuid(), caller.getEmail());
        auditLifecycle(AuditEventType.SHOP_STAFF_REACTIVATED, caller, target, revocation, auditContext);
        return UserResponseDTO.from(target);
    }

    /**
     * The target, locked ({@code SELECT ... FOR UPDATE}, the lock every admin
     * writer of {@code users.active} takes), or 404 when it is outside the
     * caller's scope or gone: staff at other scopes are never disclosed.
     */
    private User lockManageableTarget(User caller, UUID userUuid) {
        User found = userRepository.findByUserUuid(userUuid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff member not found"));
        User target = found.getId() == null ? null : userRepository.lockById(found.getId()).orElse(null);
        if (target == null || !callerMayManageTarget(caller, target)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff member not found");
        }
        return target;
    }

    /** The reset's scope, plus SUPER_ADMIN, who oversees every merchant. Plain shop staff only. */
    private boolean callerMayManageTarget(User caller, User target) {
        if (isPlatformOwner(caller)) {
            return isPlainShopStaff(target);
        }
        return callerMayResetTarget(caller, target);
    }

    private void auditLifecycle(AuditEventType type, User caller, User target,
                                AccountSessionRevoker.Revocation revocation, AuditContext auditContext) {
        java.util.Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        metadata.put("role", target.hasRole(User.Role.SHOP_ADMIN) ? "SHOP_ADMIN" : "SHOP_USER");
        metadata.put("merchantId", target.getLoyaltyMerchantId() == null ? "" : target.getLoyaltyMerchantId().toString());
        metadata.put("shopId", target.getLoyaltyShopId() == null ? "" : target.getLoyaltyShopId().toString());
        metadata.put("tokenVersion", revocation.tokenVersion());
        metadata.put("refreshTokensRevoked", revocation.refreshTokensRevoked());
        metadata.put("resetCodesDeleted", revocation.resetCodesDeleted());
        auditService.recordRequired(type, caller.getEmail(), AuditService.ACTOR_TYPE_USER,
                String.valueOf(target.getUserUuid()), AuditService.TARGET_TYPE_USER, metadata,
                auditContext == null ? AuditContext.none() : auditContext);
    }

    private void requireLifecycle() {
        if (accountSessionRevoker == null || auditService == null) {
            throw new IllegalStateException("ShopStaffService session lifecycle is not wired");
        }
    }

    /**
     * Encodes the creator-resets-subordinate hierarchy. Returns false (and the
     * caller surfaces 404) for cross-shop, cross-merchant, or wrong-role
     * combinations. Top-level callers (SUPER_ADMIN) intentionally fall through
     * to false here — they go via {@code /admin/users/{id}/reset-temp-password}
     * instead.
     */
    private boolean callerMayResetTarget(User caller, User target) {
        // Only a PLAIN shop-staff account is its employer's to reset. One that
        // also runs or works in a business holds authority the employer never
        // granted, and replacing its password would lock that business out.
        if (!isPlainShopStaff(target)) {
            return false;
        }
        // Each hat is checked on its own and either may allow it: an account can
        // be a shop admin somewhere AND a merchant admin of its own business.
        // The shop hat first — it needs no loyalty call.
        //
        // SHOP_ADMIN: a SHOP_USER at the caller's own shop. A SHOP_ADMIN can't
        // reset a peer SHOP_ADMIN — only the MERCHANT_ADMIN above them can.
        // Reset by the merchant admin keeps shop authority unambiguous.
        if (caller.hasRole(User.Role.SHOP_ADMIN) && target.hasRole(User.Role.SHOP_USER)) {
            UUID callerShop = caller.getLoyaltyShopId();
            if (callerShop != null && callerShop.equals(target.getLoyaltyShopId())) {
                return true;
            }
        }
        // MERCHANT_ADMIN: shop staff of a merchant the caller's ORGANIZATION owns.
        // This used to compare the caller's own row-stamped loyaltyMerchantId,
        // which a real merchant admin never has (so every reset was a 404) and
        // a cashier who gained MERCHANT_ADMIN does have — their employer's.
        if (caller.hasRole(User.Role.MERCHANT_ADMIN)
                && (target.hasRole(User.Role.SHOP_ADMIN) || target.hasRole(User.Role.SHOP_USER))) {
            UUID targetMerchant = target.getLoyaltyMerchantId();
            return targetMerchant != null && resolveCallerMerchantIds(caller).contains(targetMerchant);
        }
        return false;
    }

    /** Roles a resettable shop-staff account may hold. CUSTOMER grants nothing
     *  over anyone, so a cashier who also shops stays resettable. */
    private static final Set<String> PLAIN_SHOP_STAFF_ROLES = Set.copyOf(User.roleNames(
            User.Role.SHOP_ADMIN, User.Role.SHOP_USER, User.Role.CUSTOMER));

    /**
     * Holds a shop role, nothing beyond {@link #PLAIN_SHOP_STAFF_ROLES}, and no
     * organization membership. A shop-staff account that gained MERCHANT_ADMIN
     * (a business of its own) or joined an organization (an ADMIN colleague is a
     * merchant admin in loyalty with no role at all) is someone else's account
     * too; it resets its own password through forgot-password.
     */
    private boolean isPlainShopStaff(User target) {
        if (!target.hasRole(User.Role.SHOP_ADMIN) && !target.hasRole(User.Role.SHOP_USER)) {
            return false;
        }
        if (!PLAIN_SHOP_STAFF_ROLES.containsAll(target.getRoles())) {
            return false;
        }
        return target.getId() != null && !organizationMembers.existsByUserId(target.getId());
    }

    private User buildStaff(String firstName, String middleName, String lastName,
                            String email, String phone,
                            User.Role role, UUID merchantId, UUID shopId, String tempPassword) {
        // An InnBucks STAFF address is never shop staff (V44): the temporary
        // password would go to the merchant admin who created it, handing them a
        // login at a staff address. FIRST — before the bootstrap-admin and
        // duplicate checks — so this path cannot confirm which staff addresses
        // exist, the platform admin's among them.
        staffEligibility.requireEmailNotReserved(email, currentCallerName(), "shop_staff_create");
        // Shop staff are never minted at the platform admin's address. A row left here is one a rotated
        // BOOTSTRAP_ADMIN_EMAIL (or a deleted admin row) could hand SUPER_ADMIN
        // to, with the temporary password already in a merchant admin's hands.
        // Same message as the duplicate case so the address isn't confirmed.
        if (BootstrapAdminEmail.matches(bootstrapAdminEmail, email)) {
            log.warn("Refused shop-staff creation at the bootstrap admin address role={}", role);
            throw badRequest("Email already registered");
        }
        // Case-insensitive, like registration (V49: one account per address,
        // whatever its letter case).
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw badRequest("Email already registered");
        }
        // Canonicalise to E.164 (+<cc><national>) against this cell's country
        // BEFORE the uniqueness check and before storing, so "+263772..." and a
        // bare "0772..."/"772..." can't slip past uk_users_phone_country as two
        // different numbers, and the admin console shows one consistent format.
        String normalizedPhone = MsisdnValidator.normalizeToE164(phone, deploymentCountry)
                .orElseThrow(() -> badRequest("Invalid phone number: " + phone));
        // Step 4: composite (phone, home_country) check matching the new
        // uk_users_phone_country constraint. Staff are anchored to this cell.
        if (userRepository.existsByPhoneNumberAndHomeCountry(normalizedPhone, deploymentCountry)) {
            throw badRequest("Phone number already registered");
        }
        return User.builder()
                // Strip HTML from the free-text name fields before persisting
                // (OWASP A03 / stored-XSS). Single choke point for both the
                // SHOP_ADMIN and SHOP_USER creation paths.
                .firstName(HtmlSanitizer.stripAll(firstName))
                .middleName(HtmlSanitizer.stripAll(middleName))
                .lastName(HtmlSanitizer.stripAll(lastName))
                .email(email)
                .phoneNumber(normalizedPhone)
                .homeCountry(deploymentCountry)
                .password(passwordEncoder.encode(tempPassword))
                .roles(User.roleNames(role))
                // Grants the loyalty bundle's microservices (loyalty + payments) on the JWT.
                .defaultServices(new LinkedHashSet<>(List.of(Services.LOYALTY)))
                .active(true)
                // Created by a MERCHANT_ADMIN / SHOP_ADMIN — no SUPER_ADMIN
                // approval step, so they are approved on creation. Set it
                // explicitly so login's pending-approval check never treats shop
                // staff as a pending registration.
                .approved(true)
                .loyaltyMerchantId(merchantId)
                .loyaltyShopId(shopId)
                .build();
    }

    private static String currentCallerName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? null : auth.getName();
    }

    private User requireCaller() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return userRepository.findByEmail(auth.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Caller not found"));
    }

    /**
     * The platform owner reads and provisions shop staff for EVERY merchant.
     * The ownership checks below resolve the merchants the caller's
     * organization owns, and SUPER_ADMIN belongs to none, so without this
     * every shop answered 403 "Shop does not belong to your merchant" to the
     * one account entitled to all of them. Keyed on the built-in role, like the
     * other guards in this class (see the NOTE in {@link #createShopAdmin}); a
     * custom role holding the same permissions stays merchant-scoped.
     */
    private static boolean isPlatformOwner(User caller) {
        return caller.hasRole(User.Role.SUPER_ADMIN);
    }

    /**
     * Whether {@link #listForShop} treats the caller as a merchant-wide reader
     * (any shop of a merchant it administers) rather than a shop-scoped one (its
     * own shop only). Merchant-wide: SUPER_ADMIN, or any caller holding
     * {@code shop-staff:merchant:read} — the permission that has always gated
     * the endpoint. Keyed on the permission, NOT on the MERCHANT_ADMIN role
     * name, so an operator who removes that code from MERCHANT_ADMIN really
     * does take merchant-wide by-shop reads away (a built-in's permissions are
     * editable). Everyone else reached the endpoint through
     * {@code shop-staff:read} and is pinned to its {@code loyaltyShopId}.
     */
    private static boolean readsMerchantWide(User caller) {
        if (isPlatformOwner(caller)) {
            return true;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> PermissionCatalog.SHOP_STAFF_MERCHANT_READ.equals(a.getAuthority()));
    }

    /**
     * A MERCHANT_ADMIN may only act on shops belonging to a merchant THEY
     * administer. Resolves the caller's merchant set (see
     * {@link #resolveCallerMerchantIds}) and requires the shop's merchantId to be
     * in it; otherwise 403 "Shop does not belong to your merchant".
     */
    private void requireCallerOwnsShop(User caller, String shopMerchantId) {
        if (shopMerchantId == null || shopMerchantId.isBlank()) {
            throw forbidden("Shop does not belong to your merchant");
        }
        UUID shopMerchant;
        try {
            shopMerchant = UUID.fromString(shopMerchantId);
        } catch (IllegalArgumentException e) {
            throw forbidden("Shop does not belong to your merchant");
        }
        if (!resolveCallerMerchantIds(caller).contains(shopMerchant)) {
            throw forbidden("Shop does not belong to your merchant");
        }
    }

    /**
     * The set of merchants a caller administers: every loyalty merchant owned by
     * the organization their session acts for, provided they RUN that
     * organization (OWNER or ADMIN, read live — a demotion takes effect at once,
     * not at the next refresh). Nothing else.
     *
     * <p>In particular the row's {@code loyaltyMerchantId} is NOT folded in. It
     * is stamped on shop staff and says where the account WORKS, not what it
     * administers. It used to be folded in "defensively", and that is how a
     * cashier who gained MERCHANT_ADMIN through an approved service request (to
     * run a marketplace business of their own) administered every shop of their
     * EMPLOYER's merchant: listed all its staff, created shop admins there with
     * an email and phone of their choosing, and reset its staff's passwords.
     * Their own shop hat is untouched — the shop-scoped paths read
     * {@code loyaltyShopId} directly and never come through here.
     *
     * <p>This used to ask loyalty for the merchants bound to the caller's EMAIL
     * ({@code merchants.admin_email}). Ownership is the organization now, in
     * loyalty as everywhere else, so an email is no longer an ownership key.
     *
     * <p>Every miss is an empty set — no organization chosen, not a member, a
     * STAFF member, or a loyalty outage — and an empty set fails every
     * ownership check closed.
     */
    private java.util.Set<UUID> resolveCallerMerchantIds(User caller) {
        java.util.Set<UUID> ids = new java.util.LinkedHashSet<>();
        UUID organizationId = AuthenticatedCaller.organizationId(
                SecurityContextHolder.getContext().getAuthentication());
        if (organizationId != null && runsOrganization(caller, organizationId)) {
            ids.addAll(loyaltyServiceClient.merchantIdsForOrganization(organizationId));
        }
        // A business whose loyalty service is suspended (V53) administers none
        // of its merchants' staff here, as loyalty refuses it there.
        if (!ids.isEmpty() && suspendedMerchants != null) {
            suspendedMerchants.findSuspendedAmong(ids).forEach(ids::remove);
        }
        return ids;
    }

    /** Ends sessions on a dismissal, a reactivation and a password reset (FC-86). */
    private AccountSessionRevoker accountSessionRevoker;
    /** The REQUIRED audit of a dismissal or a reactivation (FC-86). */
    private AuditService auditService;

    /**
     * Setter, not constructor, so the hand-built tests of the create paths keep
     * compiling; Spring always calls it (required), and every path that needs
     * either collaborator fails loudly on a null one.
     */
    @org.springframework.beans.factory.annotation.Autowired
    public void setSessionLifecycle(AccountSessionRevoker accountSessionRevoker, AuditService auditService) {
        this.accountSessionRevoker = accountSessionRevoker;
        this.auditService = auditService;
    }

    /** Loyalty suspensions (V53); absent only in hand-built tests. */
    private com.innbucks.userservice.repository.SuspendedLoyaltyMerchantRepository suspendedMerchants;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSuspendedMerchants(
            com.innbucks.userservice.repository.SuspendedLoyaltyMerchantRepository suspendedMerchants) {
        this.suspendedMerchants = suspendedMerchants;
    }

    private boolean runsOrganization(User caller, UUID organizationId) {
        if (caller.getId() == null) return false;
        return organizationMembers.findByOrganizationIdAndUserId(organizationId, caller.getId())
                .map(m -> m.getRole() == OrganizationMember.Role.OWNER
                        || m.getRole() == OrganizationMember.Role.ADMIN)
                .orElse(false);
    }

    private ResponseStatusException badRequest(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    private ResponseStatusException forbidden(String msg) {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, msg);
    }
}
