package com.innbucks.userservice.security;

import com.innbucks.userservice.entity.User;
import com.innbucks.userservice.repository.SuspendedLoyaltyMerchantRepository;
import com.innbucks.userservice.repository.SuspendedOrganizerRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * The mint withholds the roles a suspended service grants (V53): the organizer
 * role from the people a ticketing suspension was placed on (V63), the shop
 * roles from a cashier of a suspended loyalty merchant. Everything else is
 * minted as before. Who a ticketing suspension is on is
 * {@code ServiceSuspensionIT}'s, against the real query.
 */
class ServiceSuspensionFilterTest {

    private final SuspendedOrganizerRepository organizers = mock(SuspendedOrganizerRepository.class);
    private final SuspendedLoyaltyMerchantRepository suspended = mock(SuspendedLoyaltyMerchantRepository.class);
    private final ServiceSuspensionFilter filter = new ServiceSuspensionFilter(organizers, suspended);

    private static User account(long id, UUID merchant) {
        return User.builder().id(id).userUuid(UUID.randomUUID()).password("x").loyaltyMerchantId(merchant).build();
    }

    @Test
    void anOrganizerATicketingSuspensionIsOn_isMintedWithoutTheRole() {
        when(organizers.isSuspended(7L)).thenReturn(true);

        assertThat(filter.withholdSuspended(account(7, null), List.of("EVENT_ORGANIZER", "MERCHANT_ADMIN", "CUSTOMER")))
                .containsExactly("MERCHANT_ADMIN", "CUSTOMER");
    }

    @Test
    void anOrganizerWithNothingSuspended_keepsTheRole() {
        when(organizers.isSuspended(anyLong())).thenReturn(false);

        assertThat(filter.withholdSuspended(account(7, null), List.of("EVENT_ORGANIZER")))
                .containsExactly("EVENT_ORGANIZER");
    }

    @Test
    void aCashierOfASuspendedMerchant_losesBothShopRoles() {
        UUID merchant = UUID.randomUUID();
        when(suspended.existsById(merchant)).thenReturn(true);

        assertThat(filter.withholdSuspended(account(9, merchant), List.of("SHOP_ADMIN", "SHOP_USER", "CUSTOMER")))
                .containsExactly("CUSTOMER");
    }

    @Test
    void aCashierOfAnotherMerchant_keepsTheShopRole() {
        UUID merchant = UUID.randomUUID();
        when(suspended.existsById(merchant)).thenReturn(false);

        assertThat(filter.withholdSuspended(account(9, merchant), List.of("SHOP_USER"))).containsExactly("SHOP_USER");
    }

    @Test
    void anAccountWithNeitherRole_isNotLookedUp() {
        assertThat(filter.withholdSuspended(account(3, UUID.randomUUID()), List.of("CUSTOMER")))
                .containsExactly("CUSTOMER");
        verifyNoInteractions(organizers, suspended);
    }
}
