package com.innbucks.bookingservice.export;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class CsvTest {

    @Test
    void aCell_isQuotedWhenItMust_andOtherwiseAsItIs() {
        assertThat(Csv.cell(null)).isEmpty();
        assertThat(Csv.cell("")).isEmpty();
        assertThat(Csv.cell("Tariro Ncube")).isEqualTo("Tariro Ncube");
        assertThat(Csv.cell("Ncube, Tariro \"T\"")).isEqualTo("\"Ncube, Tariro \"\"T\"\"\"");
        assertThat(Csv.cell("two\nlines")).isEqualTo("\"two\nlines\"");
        assertThat(Csv.cell(new BigDecimal("-4.50"))).isEqualTo("-4.50");
        assertThat(Csv.cell("+263771234567")).isEqualTo("+263771234567");
    }

    @ParameterizedTest
    @ValueSource(strings = {"=1+1", "+263771234567+1", "-1", "@SUM(A1)", "\t=1", "\r=1"})
    void aTextASpreadsheetWouldRun_isDefused(String typed) {
        assertThat(Csv.cell(typed).replace("\"", "")).isEqualTo("'" + typed);
    }
}
