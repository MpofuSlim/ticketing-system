package com.innbucks.bookingservice.dto;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** TIC-180: a handover's optional currency is USD or ZWG, any case; anything else is refused. */
class AgentHandoverRequestCurrencyTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private Set<ConstraintViolation<AgentHandoverRequestDTO>> validate(String currency) {
        AgentHandoverRequestDTO r = new AgentHandoverRequestDTO();
        r.setAmount(new BigDecimal("100.00"));
        r.setCurrency(currency);
        return validator.validate(r);
    }

    @Test
    void usdZwgOrNone_areAccepted() {
        assertThat(validate(null)).isEmpty();
        assertThat(validate("USD")).isEmpty();
        assertThat(validate(" zwg ")).isEmpty();
    }

    @Test
    void anyOtherCurrency_isRefused_inTheBookingsOwnWords() {
        assertThat(validate("ZAR")).singleElement().satisfies(v -> {
            assertThat(v.getPropertyPath().toString()).isEqualTo("currency");
            assertThat(v.getMessage()).isEqualTo("Must be USD or ZWG.");
        });
    }
}
