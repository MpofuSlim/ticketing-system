package com.innbucks.userservice.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.innbucks.userservice.entity.Organization;
import com.innbucks.userservice.entity.OrganizationMember;
import com.innbucks.userservice.entity.OrganizationProduct;
import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.exception.OrganizationException;
import com.innbucks.userservice.repository.OrganizationMemberRepository;
import com.innbucks.userservice.repository.OrganizationProductRepository;
import com.innbucks.userservice.repository.OrganizationRepository;
import com.innbucks.userservice.repository.PosApiKeyRepository;
import com.innbucks.userservice.security.ServiceSuspensionFilter;
import com.innbucks.userservice.service.OrganizationService;
import com.innbucks.userservice.testsupport.StaffItSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static com.innbucks.userservice.controller.AdminServiceSuspensionController.EXAMPLE_ALREADY_SUSPENDED;
import static com.innbucks.userservice.controller.AdminServiceSuspensionController.EXAMPLE_EVENTS_ON_SALE;
import static com.innbucks.userservice.controller.AdminServiceSuspensionController.EXAMPLE_NOT_SUSPENDED;
import static com.innbucks.userservice.controller.AdminServiceSuspensionController.EXAMPLE_UNKNOWN_PRODUCT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Suspending and reinstating one service of a business (V53), end to end
 * against real Postgres and the real sign-in: what a suspension reaches (the
 * organizer role of the people who run the business's ticketing, a merchant's
 * cashiers and till keys), that a ticketing one stays on the people it was
 * placed on (V63), the refusals
 * compared strictly with their Swagger examples, and a reinstate that gives it
 * all back. InnRewards and event-service are the only mocks.
 */
class ServiceSuspensionIT extends StaffItSupport {

    @MockitoBean LoyaltyServiceClient loyalty;
    @MockitoBean EventServiceClient events;

    @Autowired OrganizationRepository organizations;
    @Autowired OrganizationMemberRepository members;
    @Autowired OrganizationProductRepository products;
    @Autowired PosApiKeyRepository keys;
    @Autowired ServiceSuspensionFilter suspensionFilter;
    @Autowired OrganizationService organizationService;

    private static UsernamePasswordAuthenticationToken superAdmin() {
        return new UsernamePasswordAuthenticationToken(ADMIN_EMAIL, null, List.of(
                new SimpleGrantedAuthority("organizations:manage"), new SimpleGrantedAuthority("organizations:read"),
                new SimpleGrantedAuthority("pos-keys:manage"), new SimpleGrantedAuthority("pos-keys:read")));
    }

    private User owner(User.Role... roles) {
        return users.save(User.builder().firstName("Rudo").lastName("Moyo")
                .email("rudo-" + unique() + "@moyo-fresh.example").phoneNumber(phone())
                .password(passwordEncoder.encode(PASSWORD)).roles(User.roleNames(roles))
                .active(true).approved(true).mfaEnabled(true).mfaSecret(TOTP_SECRET).build());
    }

    private Organization business(User owner, String product) {
        Organization org = organizations.save(Organization.builder().id(UUID.randomUUID())
                .name("Moyo Fresh Foods " + unique()).build());
        members.save(OrganizationMember.builder().id(UUID.randomUUID()).organizationId(org.getId())
                .userId(owner.getId()).role(OrganizationMember.Role.OWNER).build());
        products.save(OrganizationProduct.builder().id(UUID.randomUUID()).organizationId(org.getId())
                .product(product).status(OrganizationProduct.Status.ACTIVE).build());
        return org;
    }

    private void colleague(Organization org, User person, OrganizationMember.Role role) {
        members.save(OrganizationMember.builder().id(UUID.randomUUID()).organizationId(org.getId())
                .userId(person.getId()).role(role).build());
    }

    private ResultActions suspend(UUID org, String product) throws Exception {
        return mockMvc.perform(post("/admin/organizations/{id}/products/{p}/suspend", org, product)
                .with(authentication(superAdmin())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Approved for this business by mistake (OPS-1204).\"}"));
    }

    private ResultActions reinstate(UUID org, String product) throws Exception {
        return mockMvc.perform(post("/admin/organizations/{id}/products/{p}/reinstate", org, product)
                .with(authentication(superAdmin())));
    }

    private ResultActions exchange(String key) throws Exception {
        return mockMvc.perform(post("/auth/pos/token").header("X-Api-Key", key));
    }

    private JsonNode refresh(JsonNode session) throws Exception {
        return data(mockMvc.perform(post("/auth/refresh")
                        .header("Authorization", "Bearer " + session.at("/refreshToken").asText())
                        .header("X-Device-Id", DEVICE))
                .andExpect(status().isOk()));
    }

    @Test
    void loyalty_stopsTheMerchantsCashiersAndTillKeys_untilReinstated() throws Exception {
        User owner = owner(User.Role.MERCHANT_ADMIN);
        Organization org = business(owner, "loyalty");
        UUID merchant = UUID.randomUUID();
        User cashier = users.save(User.builder().firstName("Tendai").lastName("Dube")
                .email("tendai-" + unique() + "@moyo-fresh.example").phoneNumber(phone())
                .password(passwordEncoder.encode(PASSWORD)).roles(User.roleNames(User.Role.SHOP_USER))
                .loyaltyMerchantId(merchant).loyaltyShopId(UUID.randomUUID()).active(true).approved(true).build());
        String key = data(mockMvc.perform(post("/admin/pos-keys").with(authentication(superAdmin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Moyo till\",\"merchantId\":\"%s\"}".formatted(merchant)))
                .andExpect(status().isCreated())).at("/key").asText();
        UUID keyId = keys.findAll().stream().filter(k -> merchant.equals(k.getMerchantId())).findFirst()
                .orElseThrow().getId();
        exchange(key).andExpect(status().isOk());
        long cashierBefore = liveTokenVersion(cashier.getId());
        long keyBefore = keys.findById(keyId).orElseThrow().getTokenVersion();
        when(loyalty.merchantIdsForOrganizationIfKnown(org.getId())).thenReturn(Optional.of(List.of(merchant)));

        suspend(org.getId(), "loyalty")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Service suspended"))
                .andExpect(jsonPath("$.data.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.data.membersSignedOut").value(1))
                .andExpect(jsonPath("$.data.cashiersSignedOut").value(1))
                .andExpect(jsonPath("$.data.tillKeysStopped").value(1));

        assertThat(liveTokenVersion(cashier.getId())).isEqualTo(cashierBefore + 1);
        assertThat(keys.findById(keyId).orElseThrow().getTokenVersion()).isEqualTo(keyBefore + 1);
        assertThat(count("SELECT count(*) FROM suspended_loyalty_merchants WHERE organization_id = ?1",
                org.getId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_events WHERE event_type = 'ORGANIZATION_PRODUCT_SUSPENDED' "
                + "AND target_id = ?1", org.getId().toString())).isEqualTo(1);
        exchange(key).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.data.errorCode").value("pos_key_rejected"));
        User reloaded = users.findById(cashier.getId()).orElseThrow();
        assertThat(suspensionFilter.withholdSuspended(reloaded, List.of("SHOP_USER"))).isEmpty();
        mockMvc.perform(get("/admin/organizations").param("q", org.getName()).with(authentication(superAdmin())))
                .andExpect(jsonPath("$.data.content[0].products").isEmpty())
                .andExpect(jsonPath("$.data.content[0].suspendedProducts[0]").value("loyalty"));
        suspend(org.getId(), "loyalty").andExpect(status().isConflict())
                .andExpect(content().json(EXAMPLE_ALREADY_SUSPENDED, JsonCompareMode.STRICT));
        // Approving another loyalty request does not bring it back.
        assertThatThrownBy(() -> organizationService.grantProduct(owner, org.getId(), "loyalty", owner))
                .isInstanceOfSatisfying(OrganizationException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("product_suspended"));

        reinstate(org.getId(), "loyalty")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.reason").value(nullValue()));
        assertThat(count("SELECT count(*) FROM suspended_loyalty_merchants WHERE organization_id = ?1",
                org.getId())).isZero();
        exchange(key).andExpect(status().isOk());
        assertThat(suspensionFilter.withholdSuspended(reloaded, List.of("SHOP_USER"))).containsExactly("SHOP_USER");
        reinstate(org.getId(), "loyalty").andExpect(status().isConflict())
                .andExpect(content().json(EXAMPLE_NOT_SUSPENDED, JsonCompareMode.STRICT));
    }

    @Test
    void ticketing_isRefusedWhileEventsAreOnSale_thenWithdrawsTheOrganizerRoleUntilReinstated() throws Exception {
        User owner = owner(User.Role.EVENT_ORGANIZER);
        Organization org = business(owner, "ticketing");
        JsonNode session = signIn(owner.getEmail());
        assertThat(strings(claims(session.at("/token").asText()).path("roles"))).contains("EVENT_ORGANIZER");

        when(events.liveEventCount(anyCollection())).thenReturn(OptionalLong.of(2));
        suspend(org.getId(), "ticketing").andExpect(status().isConflict())
                .andExpect(content().json(EXAMPLE_EVENTS_ON_SALE, JsonCompareMode.STRICT));

        when(events.liveEventCount(anyCollection())).thenReturn(OptionalLong.of(0));
        suspend(org.getId(), "ticketing").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membersSignedOut").value(1));
        // Each refresh rotates the token: the next one must present the successor, or it reads as reuse.
        JsonNode rotated = refresh(session);
        JsonNode suspended = claims(rotated.at("/token").asText());
        assertThat(strings(suspended.path("roles"))).doesNotContain("EVENT_ORGANIZER");
        assertThat(suspended.has("organizerUuid")).isFalse();

        reinstate(org.getId(), "ticketing").andExpect(status().isOk());
        JsonNode back = claims(refresh(rotated).at("/token").asText());
        assertThat(strings(back.path("roles"))).contains("EVENT_ORGANIZER");
        assertThat(back.path("organizerUuid").asText()).isEqualTo(owner.getUserUuid().toString());
    }

    @Test
    void ticketing_staysOnAnOwnerWhoHandsTheBusinessOver_andLeavesIt_untilReinstated() throws Exception {
        User owner = owner(User.Role.EVENT_ORGANIZER);
        User partner = owner(User.Role.EVENT_ORGANIZER);
        Organization org = business(owner, "ticketing");
        JsonNode session = signIn(owner.getEmail());
        when(events.liveEventCount(anyCollection())).thenReturn(OptionalLong.of(0));
        suspend(org.getId(), "ticketing").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.otherOrganizers").doesNotExist());
        session = refresh(session);
        assertThat(roles(session)).doesNotContain("EVENT_ORGANIZER");

        // Another owner, and no longer one themselves: the same calls the portal makes.
        mockMvc.perform(post("/organizations/{id}/members", org.getId()).header("Authorization", bearer(session))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"role\":\"OWNER\"}".formatted(partner.getEmail())))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/organizations/{id}/members/{person}", org.getId(), owner.getUserUuid())
                        .header("Authorization", bearer(session)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"STAFF\"}"))
                .andExpect(status().isOk());
        session = refresh(session);
        assertThat(roles(session)).doesNotContain("EVENT_ORGANIZER");
        assertThat(claims(session.at("/token").asText()).has("organizerUuid")).isFalse();

        mockMvc.perform(delete("/organizations/{id}/members/{person}", org.getId(), owner.getUserUuid())
                        .header("Authorization", bearer(session)))
                .andExpect(status().isOk());
        session = refresh(session);
        assertThat(roles(session)).doesNotContain("EVENT_ORGANIZER");

        // The partner became an owner afterwards: the suspension was never placed on them.
        assertThat(roles(signIn(partner.getEmail()))).contains("EVENT_ORGANIZER");

        reinstate(org.getId(), "ticketing").andExpect(status().isOk());
        session = refresh(session);
        assertThat(roles(session)).contains("EVENT_ORGANIZER");
        assertThat(listed(org)).isZero();
    }

    /** Who owns the business is not who runs its ticketing: the owner here organizes nothing. */
    @Test
    void ticketing_reachesAMemberWhoseOnlyTicketingBusinessThisIs_andCountsTheirEvents() throws Exception {
        User owner = owner(User.Role.MERCHANT_ADMIN);
        User organizer = owner(User.Role.EVENT_ORGANIZER);
        Organization org = business(owner, "ticketing");
        colleague(org, organizer, OrganizationMember.Role.ADMIN);
        // A business of their own, and not one with ticketing: the role is for this one.
        business(organizer, "marketplace");
        when(events.liveEventCount(List.of(organizer.getUserUuid()))).thenReturn(OptionalLong.of(1));

        suspend(org.getId(), "ticketing").andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("events_on_sale"));

        when(events.liveEventCount(List.of(organizer.getUserUuid()))).thenReturn(OptionalLong.of(0));
        suspend(org.getId(), "ticketing").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.otherOrganizers").doesNotExist());
        assertThat(listed(org)).isEqualTo(2);
        assertThat(organizerRole(organizer)).isFalse();
    }

    @Test
    void ticketing_leavesAMemberOfAnotherTicketingBusinessAlone_andNamesThem() throws Exception {
        User owner = owner(User.Role.EVENT_ORGANIZER);
        User organizer = owner(User.Role.EVENT_ORGANIZER);
        User cashier = owner(User.Role.MERCHANT_ADMIN);
        Organization org = business(owner, "ticketing");
        colleague(org, organizer, OrganizationMember.Role.ADMIN);
        colleague(org, cashier, OrganizationMember.Role.STAFF);
        business(organizer, "ticketing");
        when(events.liveEventCount(List.of(owner.getUserUuid()))).thenReturn(OptionalLong.of(0));

        suspend(org.getId(), "ticketing").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membersSignedOut").value(3))
                .andExpect(jsonPath("$.data.otherOrganizers", hasSize(1)))
                .andExpect(jsonPath("$.data.otherOrganizers[0].userUuid").value(organizer.getUserUuid().toString()))
                .andExpect(jsonPath("$.data.otherOrganizers[0].email").value(organizer.getEmail()))
                .andExpect(jsonPath("$.data.otherOrganizers[0].role").value("ADMIN"));

        assertThat(organizerRole(owner)).isFalse();
        assertThat(organizerRole(organizer)).isTrue();
        assertThat(listed(org)).isEqualTo(1);
    }

    @Test
    void anotherTicketingBusiness_isOneWhoseTicketingIsOn() {
        User person = owner(User.Role.EVENT_ORGANIZER);
        List<Long> asked = List.of(person.getId());
        Organization org = business(owner(User.Role.EVENT_ORGANIZER), "ticketing");
        colleague(org, person, OrganizationMember.Role.ADMIN);
        assertThat(members.findInAnotherTicketingBusiness(org.getId(), asked)).isEmpty();

        // Any place in it counts, not only owning it.
        Organization other = business(owner(User.Role.EVENT_ORGANIZER), "ticketing");
        colleague(other, person, OrganizationMember.Role.STAFF);
        assertThat(members.findInAnotherTicketingBusiness(org.getId(), asked)).containsExactly(person.getId());

        suspendedAlready(other);
        assertThat(members.findInAnotherTicketingBusiness(org.getId(), asked)).isEmpty();

        sql("UPDATE organization_products SET status = 'ACTIVE' WHERE organization_id = ?1", other.getId());
        sql("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?1", other.getId());
        assertThat(members.findInAnotherTicketingBusiness(org.getId(), asked)).isEmpty();
    }

    @Test
    void someoneSuspendedInTwoBusinesses_waitsForBoth() throws Exception {
        User owner = owner(User.Role.EVENT_ORGANIZER);
        Organization first = business(owner, "ticketing");
        Organization second = business(owner, "ticketing");
        when(events.liveEventCount(anyCollection())).thenReturn(OptionalLong.of(0));
        suspend(first.getId(), "ticketing").andExpect(status().isOk());
        suspend(second.getId(), "ticketing").andExpect(status().isOk());

        reinstate(first.getId(), "ticketing").andExpect(status().isOk());
        assertThat(organizerRole(owner)).isFalse();

        reinstate(second.getId(), "ticketing").andExpect(status().isOk());
        assertThat(organizerRole(owner)).isTrue();
    }

    /** A build from before V63 changes the product row alone, during a rollout or after a rollback. */
    @Test
    void whatABuildThatDoesNotKnowTheListLeavesBehind_isReadRight() throws Exception {
        User owner = owner(User.Role.EVENT_ORGANIZER);
        User organizer = owner(User.Role.EVENT_ORGANIZER);
        User former = owner(User.Role.EVENT_ORGANIZER);
        Organization org = business(owner, "ticketing");
        colleague(org, organizer, OrganizationMember.Role.ADMIN);
        business(organizer, "ticketing");

        // It suspended ticketing and listed nobody: the owners are withheld, as it had it.
        suspendedAlready(org);
        assertThat(organizerRole(owner)).isFalse();
        assertThat(organizerRole(organizer)).isTrue();

        // It reinstated ticketing and left the list: nobody is withheld.
        sql("INSERT INTO suspended_organizers (organization_id, user_id, suspended_at) VALUES (?1, ?2, now()), "
                + "(?1, ?3, now())", org.getId(), owner.getId(), former.getId());
        sql("UPDATE organization_products SET status = 'ACTIVE' WHERE organization_id = ?1", org.getId());
        assertThat(organizerRole(owner)).isTrue();
        assertThat(organizerRole(former)).isTrue();

        // The next suspension lists the owners afresh: a former one is not taken up again.
        when(events.liveEventCount(anyCollection())).thenReturn(OptionalLong.of(0));
        suspend(org.getId(), "ticketing").andExpect(status().isOk());
        assertThat(listed(org)).isEqualTo(1);
        assertThat(organizerRole(owner)).isFalse();
        assertThat(organizerRole(former)).isTrue();
    }

    /** As a build from before V63 leaves a suspended service: the product row, and nobody listed. */
    private void suspendedAlready(Organization org) {
        sql("UPDATE organization_products SET status = 'SUSPENDED' WHERE organization_id = ?1", org.getId());
    }

    private static String bearer(JsonNode session) {
        return "Bearer " + session.at("/token").asText();
    }

    private List<String> roles(JsonNode session) throws Exception {
        return strings(claims(session.at("/token").asText()).path("roles"));
    }

    /** Whether the next token minted for this account carries the organizer role. */
    private boolean organizerRole(User person) {
        return suspensionFilter.withholdSuspended(users.findById(person.getId()).orElseThrow(),
                List.of("EVENT_ORGANIZER")).contains("EVENT_ORGANIZER");
    }

    private long listed(Organization org) {
        return count("SELECT count(*) FROM suspended_organizers WHERE organization_id = ?1", org.getId());
    }

    private void sql(String statement, Object... args) {
        tx().executeWithoutResult(status -> {
            var query = em.createNativeQuery(statement);
            for (int i = 0; i < args.length; i++) query.setParameter(i + 1, args[i]);
            query.executeUpdate();
        });
    }

    @Test
    void anUnknownProduct_isA400() throws Exception {
        User owner = owner(User.Role.MERCHANT_ADMIN);
        Organization org = business(owner, "marketplace");

        suspend(org.getId(), "payroll").andExpect(status().isBadRequest())
                .andExpect(content().json(EXAMPLE_UNKNOWN_PRODUCT, JsonCompareMode.STRICT));
    }
}
