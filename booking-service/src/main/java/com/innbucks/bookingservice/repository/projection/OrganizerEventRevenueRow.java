package com.innbucks.bookingservice.repository.projection;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One (organizer, event) confirmed-revenue aggregate row. Money is SUMmed per
 * booking (no item join) so the total can't fan out by ticket count.
 */
public interface OrganizerEventRevenueRow {
    UUID getOrganizerUuid();

    UUID getEventId();

    long getConfirmedBookings();

    BigDecimal getGrossSales();

    /**
     * The bookings' currency (TIC-180): a ZWG booking's total is in ZWG and is
     * never summed with a USD one. NULL for bookings made before V50, which are
     * the cell's: the caller folds them into the cell currency.
     */
    String getCurrency();
}
