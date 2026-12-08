package com.innbucks.common.email;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BrandedEmailRendererCodeTest {

    private static final String SUBJECT = "Your Foundry password reset code is 881930";
    private static final String BODY = "Your Foundry password reset code is 881930. It expires in 5 minutes.";

    @Test
    void theCodeStandsAlone_aboveTheMessage_asOneTextNode() {
        String html = BrandedEmailRenderer.render(SUBJECT, BODY, null, null,
                new BrandedEmailRenderer.OneTimeCode("881930"));

        // One run of text, so a copy takes the whole code and nothing else.
        assertThat(html).contains(";\">881930</span>");
        assertThat(html.indexOf(">881930</span>")).isLessThan(html.indexOf("<p style"));
        assertThat(html).contains(BODY);
    }

    @Test
    void noCode_rendersExactlyWhatTheShorterFormRenders() {
        assertThat(BrandedEmailRenderer.render(SUBJECT, BODY, null, null, null))
                .isEqualTo(BrandedEmailRenderer.render(SUBJECT, BODY, null, null))
                .isEqualTo(BrandedEmailRenderer.render(SUBJECT, BODY, null));
    }

    @Test
    void aCodeIsLettersAndDigitsOnly_soNothingElseCanBePutInTheBox() {
        for (String bad : new String[] {null, "", "123", "12345678901234", "88 1930", "<b>1</b>", "881930."}) {
            assertThatThrownBy(() -> new BrandedEmailRenderer.OneTimeCode(bad))
                    .as(String.valueOf(bad))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        new BrandedEmailRenderer.OneTimeCode("STI4X9");
    }
}
