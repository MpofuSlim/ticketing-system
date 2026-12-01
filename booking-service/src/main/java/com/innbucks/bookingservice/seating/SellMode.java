package com.innbucks.bookingservice.seating;

/**
 * How a seating plan block sells (TIC-36).
 */
public enum SellMode {
    /** A place is named on every ticket: a seat, or a unit sold whole. */
    BY_SEAT,
    /** A number of places, none named: a standing area, or unreserved seating in a stand. */
    BY_COUNT
}
