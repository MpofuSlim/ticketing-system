package com.innbucks.bookingservice.seating;

/**
 * What part of a section a seating plan block sells (TIC-6). How it sells
 * follows from the section's type: a standing section by count, a seated
 * section by seat, a units section by unit (each sold whole).
 */
public enum PlanBlockKind {
    /** The whole section: its seats, its units, or a count on a standing section. */
    SECTION,
    /** Some rows of a seated section. */
    ROWS,
    /** Some seats of a seated section, by seat key ({@code N1:A:12}). */
    SEATS,
    /** Some units of a units section, by unit code ({@code T4}). */
    UNITS
}
