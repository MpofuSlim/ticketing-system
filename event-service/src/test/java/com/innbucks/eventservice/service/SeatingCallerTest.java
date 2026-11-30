package com.innbucks.eventservice.service;

import com.innbucks.eventservice.exception.ForbiddenException;
import com.innbucks.eventservice.security.AuthDetailsKeys;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Who sees and changes venues and layouts (TIC-33). */
class SeatingCallerTest {

    private static final UUID ORGANIZER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    private static SeatingCaller as(UUID organizer, String... roles) {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken("x", null,
                Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
        token.setDetails(organizer == null ? Map.of() : Map.of(AuthDetailsKeys.ORGANIZER_UUID, organizer));
        return SeatingCaller.of(token);
    }

    @Test
    void anOrganizer_seesItsOwnAndShared_changesOnlyItsOwn() {
        SeatingCaller organizer = as(ORGANIZER, "EVENT_ORGANIZER");
        assertThat(organizer.maySee(ORGANIZER)).isTrue();
        assertThat(organizer.maySee(null)).isTrue();
        assertThat(organizer.maySee(OTHER)).isFalse();
        assertThat(organizer.maySeeUnapproved(null)).as("InnBucks' drafts").isFalse();
        assertThat(organizer.mayChange(ORGANIZER)).isTrue();
        assertThat(organizer.mayChange(null)).isFalse();
        assertThat(organizer.mayChange(OTHER)).isFalse();
        assertThat(organizer.ownerOfNew()).isEqualTo(ORGANIZER);
    }

    @Test
    void aProductOfficer_readsEverything_changesNothing() {
        SeatingCaller officer = as(null, "PRODUCT_OFFICER");
        assertThat(officer.maySee(OTHER)).isTrue();
        assertThat(officer.maySeeUnapproved(OTHER)).isTrue();
        assertThat(officer.mayChange(null)).isFalse();
        assertThat(officer.mayChange(OTHER)).isFalse();
        assertThatThrownBy(officer::ownerOfNew).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void superAdminAndProductManager_keepTheSharedCatalogue() {
        for (String role : new String[]{"SUPER_ADMIN", "PRODUCT_MANAGER"}) {
            SeatingCaller staff = as(null, role);
            assertThat(staff.mayChange(null)).isTrue();
            assertThat(staff.mayChange(OTHER)).isTrue();
            assertThat(staff.ownerOfNew()).as("what %s creates is shared", role).isNull();
        }
    }

    @Test
    void anOrganizerClaimWithoutTheRole_ownsNothing() {
        SeatingCaller customer = as(ORGANIZER, "CUSTOMER");
        assertThat(customer.organizerUuid()).isNull();
        assertThat(customer.mayChange(ORGANIZER)).isFalse();
    }
}
