package com.innbucks.bookingservice.seating;

/**
 * Whether buyers can see and book an event's seating plan (TIC-37, V40). A
 * plan is a DRAFT until it is published; the public map and seated booking
 * read only a PUBLISHED one. Sales are paused on the EVENT (event-service's
 * sales pause), never here, so the event page and the plan always agree.
 */
public enum SeatingPlanStatus {
    DRAFT,
    PUBLISHED
}
