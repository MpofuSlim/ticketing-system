package com.innbucks.bookingservice.repository;

import com.innbucks.bookingservice.repository.GuestListRows.Search;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** What a person typed into the guest list's search, read as everything it can be. */
class GuestListSearchTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\u0000", "\t\n"})
    void nothingTyped_isNoSearch(String typed) {
        assertThat(Search.of(typed)).isNull();
    }

    @ParameterizedTest
    @CsvSource({"077 123 4567,771234567", "+263 (77) 123-4567,263771234567", "4567,4567", "00263771234567,263771234567",
            // Three digits are in half the numbers there are, and a name with digits is no phone number.
            "456,", "0000,", "007 1,", "moyo 0771,", "0771234567x,"})
    void digits_arePartOfAPhoneNumber_howeverTheyAreSpaced(String typed, String phone) {
        assertThat(Search.of(typed).phone()).isEqualTo(phone);
        assertThat(Search.of(typed).text()).isEqualTo(typed);
    }

    @Test
    void aTicketNumber_isReadWholeOnly() {
        assertThat(Search.of(" 20261030-ch2f0-5v7cb ").ticketNumber()).isEqualTo("20261030-CH2F0-5V7CB");
        assertThat(Search.of("20261030CH2F05V7CB").ticketNumber()).isEqualTo("20261030-CH2F0-5V7CB");
        for (String part : new String[] {"20261030-CH2F0-5V7C", "CH2F0-5V7CB", "5V7CB"}) {
            assertThat(Search.of(part).ticketNumber()).as(part).isNull();
        }
    }

    @Test
    void aControlCharacter_isASpace() {
        assertThat(Search.of("Rufaro\u0000Moyo\n").text()).isEqualTo("Rufaro Moyo");
    }
}
