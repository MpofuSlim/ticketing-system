package com.innbucks.bookingservice.refund;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

public interface BookingRefundRepository extends JpaRepository<BookingRefund, UUID> {

    Optional<BookingRefund> findByBookingId(UUID bookingId);

    boolean existsByBookingId(UUID bookingId);

    /**
     * The refunds-owed list. Every filter is optional: a null leaves it out.
     * Newest first, then by id, so paging is a total order.
     */
    @Query("""
        SELECT r FROM BookingRefund r
        WHERE (:organizerUuid IS NULL OR r.organizerUuid = :organizerUuid)
          AND (:eventId IS NULL OR r.eventId = :eventId)
          AND (:reason IS NULL OR r.reason = :reason)
          AND (:refundedBy IS NULL OR r.refundedBy = :refundedBy)
          AND r.createdAt >= :from AND r.createdAt < :to
        ORDER BY r.createdAt DESC, r.id DESC
    """)
    Page<BookingRefund> search(@Param("organizerUuid") UUID organizerUuid,
                               @Param("eventId") UUID eventId,
                               @Param("reason") BookingRefund.Reason reason,
                               @Param("refundedBy") BookingRefund.RefundedBy refundedBy,
                               @Param("from") LocalDateTime from,
                               @Param("to") LocalDateTime to,
                               Pageable pageable);
}
