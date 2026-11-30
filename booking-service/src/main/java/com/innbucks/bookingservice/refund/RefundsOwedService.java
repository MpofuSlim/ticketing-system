package com.innbucks.bookingservice.refund;

import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.repository.BookingRepository;
import com.innbucks.bookingservice.util.PaymentMethods;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The refunds-owed list and its CSV (TIC-58). {@code organizerUuid} null = every
 * organizer (platform staff); otherwise only that organizer's events.
 */
@Service
public class RefundsOwedService {

    /** The CSV's ceiling: a larger export is narrowed by event or dates. */
    static final int MAX_CSV_ROWS = 20_000;

    private static final LocalDateTime EARLIEST = LocalDateTime.of(2000, 1, 1, 0, 0);
    private static final LocalDateTime LATEST = LocalDateTime.of(3000, 1, 1, 0, 0);

    private final BookingRefundRepository refunds;
    private final BookingRepository bookings;

    public RefundsOwedService(BookingRefundRepository refunds, BookingRepository bookings) {
        this.refunds = refunds;
        this.bookings = bookings;
    }

    /** One page of the list, newest first. {@code from}/{@code to} are UTC, half-open. */
    @Transactional(readOnly = true)
    public Page<RefundOwedDTO> list(UUID organizerUuid, UUID eventId, BookingRefund.Reason reason,
                                    BookingRefund.RefundedBy refundedBy, LocalDateTime from, LocalDateTime to,
                                    int page, int size) {
        Page<BookingRefund> rows = refunds.search(organizerUuid, eventId, reason, refundedBy,
                from == null ? EARLIEST : from, to == null ? LATEST : to,
                PageRequest.of(Math.max(page, 0), Math.max(1, Math.min(size, 200))));
        Map<UUID, Booking> buyers = buyers(rows.getContent());
        return rows.map(r -> toDto(r, buyers.get(r.getBookingId())));
    }

    /** Every matching row as CSV, newest first, at most {@value #MAX_CSV_ROWS}. */
    @Transactional(readOnly = true)
    public String csv(UUID organizerUuid, UUID eventId, BookingRefund.Reason reason,
                      BookingRefund.RefundedBy refundedBy, LocalDateTime from, LocalDateTime to) {
        StringBuilder out = new StringBuilder("refundId,eventId,eventTitle,confirmationNumber,buyerName,buyerPhone,"
                + "buyerEmail,amount,currency,pointsUsed,paymentMethod,reason,refundedBy,status,createdAtUtc\n");
        int page = 0;
        int written = 0;
        while (written < MAX_CSV_ROWS) {
            Page<BookingRefund> rows = refunds.search(organizerUuid, eventId, reason, refundedBy,
                    from == null ? EARLIEST : from, to == null ? LATEST : to, PageRequest.of(page, 500));
            Map<UUID, Booking> buyers = buyers(rows.getContent());
            for (BookingRefund r : rows.getContent()) {
                RefundOwedDTO d = toDto(r, buyers.get(r.getBookingId()));
                out.append(cell(d.getRefundId())).append(',').append(cell(d.getEventId())).append(',')
                        .append(cell(d.getEventTitle())).append(',').append(cell(d.getConfirmationNumber())).append(',')
                        .append(cell(d.getBuyerName())).append(',').append(cell(d.getBuyerPhone())).append(',')
                        .append(cell(d.getBuyerEmail())).append(',').append(cell(d.getAmount())).append(',')
                        .append(cell(d.getCurrency())).append(',').append(cell(d.getPointsUsed())).append(',')
                        .append(cell(d.getPaymentMethodLabel())).append(',').append(cell(d.getReason())).append(',')
                        .append(cell(d.getRefundedBy())).append(',').append(cell(d.getStatus())).append(',')
                        .append(cell(r.getCreatedAt())).append('\n');
                if (++written >= MAX_CSV_ROWS) {
                    break;
                }
            }
            if (!rows.hasNext()) {
                break;
            }
            page++;
        }
        return out.toString();
    }

    private Map<UUID, Booking> buyers(List<BookingRefund> rows) {
        List<UUID> ids = rows.stream().map(BookingRefund::getBookingId).toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return bookings.findAllById(ids).stream().collect(Collectors.toMap(Booking::getId, Function.identity()));
    }

    static RefundOwedDTO toDto(BookingRefund r, Booking booking) {
        return RefundOwedDTO.builder()
                .refundId(r.getId())
                .eventId(r.getEventId())
                .eventTitle(r.getEventTitle())
                .confirmationNumber(r.getConfirmationNumber())
                .buyerName(booking == null ? null : booking.getCustomerName())
                .buyerPhone(booking == null ? null : booking.getPhoneNumber())
                .buyerEmail(booking == null ? null : booking.getUserEmail())
                .amount(r.getAmount())
                .currency(r.getCurrency())
                .pointsUsed(r.getPointsUsed())
                .paymentRail(r.getPaymentRail())
                .paymentMethodLabel(r.getPaymentRail() == null ? null : PaymentMethods.label(r.getPaymentRail()))
                .reason(r.getReason())
                .refundedBy(r.getRefundedBy())
                .status(r.getStatus())
                .createdAt(r.getCreatedAt())
                .build();
    }

    /**
     * One CSV cell: quoted when it holds a comma, quote or line break, and a
     * leading {@code = + - @} is defused so a spreadsheet never runs it (a
     * phone number like +263771234567 is left as it is).
     */
    static String cell(Object value) {
        if (value == null) {
            return "";
        }
        String text = value.toString();
        if (!text.isEmpty() && "=+-@".indexOf(text.charAt(0)) >= 0 && !(value instanceof Number)
                && !text.matches("\\+\\d{6,15}")) {
            text = "'" + text;
        }
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }
}
