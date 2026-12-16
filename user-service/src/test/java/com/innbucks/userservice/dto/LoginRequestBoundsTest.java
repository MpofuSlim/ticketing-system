package com.innbucks.userservice.dto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** TIC-183: the login body's two fields are bounded before anything reads them. */
class LoginRequestBoundsTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private static LoginRequestDTO login(String identifier, String password) {
        LoginRequestDTO r = new LoginRequestDTO();
        r.setIdentifier(identifier);
        r.setPassword(password);
        return r;
    }

    @Test
    void anOrdinaryLogin_passes() {
        assertThat(VALIDATOR.validate(login("jane@example.com", "S3cret!pass"))).isEmpty();
        assertThat(VALIDATOR.validate(login("a".repeat(249) + "@x.co", "p".repeat(128)))).isEmpty();
    }

    @Test
    void anIdentifierOver254_orAPasswordOver128_isRefused() {
        assertThat(VALIDATOR.validate(login("a".repeat(255), "pw")))
                .extracting(v -> v.getPropertyPath().toString()).containsExactly("identifier");
        assertThat(VALIDATOR.validate(login("jane@example.com", "p".repeat(129))))
                .extracting(v -> v.getPropertyPath().toString()).containsExactly("password");
    }
}
