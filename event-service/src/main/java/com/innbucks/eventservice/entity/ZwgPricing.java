package com.innbucks.eventservice.entity;

/**
 * How an event's ZWG prices are set (V36, TIC-180). An event with none
 * ({@code null}) sells in USD only.
 */
public enum ZwgPricing {
    /** The USD prices at InnBucks' official rate, fixed when the tickets are held. */
    OFFICIAL_RATE,
    /** The organizer's own ZWG price per ticket type (seat-service {@code zwgPrice}). */
    OWN_PRICES
}
