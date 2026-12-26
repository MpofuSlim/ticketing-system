package com.innbucks.bookingservice.export;

/** How a value is written into a CSV file. */
public final class Csv {

    private Csv() {
    }

    /**
     * One cell: quoted when it holds a comma, a quote or a line break, and
     * defused when a spreadsheet would run it: a text that starts like a
     * formula gets a leading apostrophe. A number is left alone, and so is a
     * phone number like {@code +263771234567}.
     */
    public static String cell(Object value) {
        if (value == null) {
            return "";
        }
        String text = value.toString();
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0 && !(value instanceof Number)
                && !text.matches("\\+\\d{6,15}")) {
            text = "'" + text;
        }
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }
}
