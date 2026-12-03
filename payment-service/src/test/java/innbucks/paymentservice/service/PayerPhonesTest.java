package innbucks.paymentservice.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PayerPhonesTest {

    @Test
    @DisplayName("any spelling of a Zimbabwean mobile becomes +263 and nine digits")
    void canonical_acceptsEverySpelling() {
        assertThat(PayerPhones.canonical("0771234567")).isEqualTo("+263771234567");
        assertThat(PayerPhones.canonical("+263771234567")).isEqualTo("+263771234567");
        assertThat(PayerPhones.canonical("263771234567")).isEqualTo("+263771234567");
        assertThat(PayerPhones.canonical(" +263 77 123 4567 ")).isEqualTo("+263771234567");
        assertThat(PayerPhones.canonical("077-123-4567")).isEqualTo("+263771234567");
        assertThat(PayerPhones.canonical("771234567")).isEqualTo("+263771234567");
    }

    @Test
    @DisplayName("anything that is not a Zimbabwean mobile is refused")
    void canonical_refusesTheRest() {
        assertThat(PayerPhones.canonical(null)).isNull();
        assertThat(PayerPhones.canonical(" ")).isNull();
        assertThat(PayerPhones.canonical("0242123456")).isNull();      // a landline
        assertThat(PayerPhones.canonical("+27821234567")).isNull();    // South Africa
        assertThat(PayerPhones.canonical("07712345")).isNull();        // too short
        assertThat(PayerPhones.canonical("077123456789")).isNull();    // too long
        assertThat(PayerPhones.canonical("0771234567x")).isNull();
        assertThat(PayerPhones.canonical("tel:0771234567")).isNull();
    }

    @Test
    @DisplayName("two spellings of one phone are the same number; missing is never the same")
    void sameNumber() {
        assertThat(PayerPhones.sameNumber("+263771234567", "0771234567")).isTrue();
        assertThat(PayerPhones.sameNumber("+263771234567", "+263781234567")).isFalse();
        assertThat(PayerPhones.sameNumber(null, "0771234567")).isFalse();
        assertThat(PayerPhones.sameNumber("0771234567", null)).isFalse();
    }
}
