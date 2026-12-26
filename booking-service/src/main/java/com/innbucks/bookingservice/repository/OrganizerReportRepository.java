package com.innbucks.bookingservice.repository;

import com.innbucks.bookingservice.entity.Booking;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.lang.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The organizer and sales-agent reports' own reads of {@link Booking}, apart
 * from the transactional booking CRUD in {@link BookingRepository}. What the
 * reports add up comes from {@link OrganizerReportRows}, already added up by
 * Postgres: no query here loads a report's bookings.
 */
public interface OrganizerReportRepository extends Repository<Booking, UUID> {

    /** These bookings with their tickets, in no order: one page of the bookings ledger. */
    @Query("SELECT DISTINCT b FROM Booking b LEFT JOIN FETCH b.items WHERE b.id IN :ids")
    List<Booking> findWithItemsByIdIn(@Param("ids") java.util.Collection<UUID> ids);

    /** The agent rows an account has sold under (V36): whose handovers are that account's. */
    @Query("""
        SELECT DISTINCT b.soldByAgentId FROM Booking b
        WHERE b.soldByAgentId IS NOT NULL AND b.soldByUserUuid = :sellerUserUuid
    """)
    List<UUID> findAgentIdsSoldBy(@Param("sellerUserUuid") UUID sellerUserUuid);

    /**
     * Whether this agent row has sold for the organizer (V36), and, with an
     * event, for that event: what a handover is recorded against. Read from
     * the bookings, so it asks no other service.
     */
    @Query("""
        SELECT COUNT(b) > 0 FROM Booking b
        WHERE b.soldByAgentId = :agentId
          AND b.tenantUserUuid = :organizerUuid
          AND (:eventId IS NULL OR b.eventId = :eventId)
    """)
    boolean agentHasSoldFor(@Param("organizerUuid") UUID organizerUuid,
                            @Param("agentId") UUID agentId,
                            @Param("eventId") @Nullable UUID eventId);

    /** One agent row's name, as its latest sale stored it. */
    interface AgentName {
        UUID getAgentId();
        String getName();
    }

    /**
     * The name each of these agent rows last sold under (sold_by_name, the
     * name the organizer gave the agent), for a report row with no sale in
     * its window (only a handover).
     */
    @Query(value = """
        SELECT DISTINCT ON (sold_by_agent_id) sold_by_agent_id AS agentId, sold_by_name AS name
        FROM bookings
        WHERE sold_by_agent_id IN (:agentIds)
        ORDER BY sold_by_agent_id, created_at DESC
    """, nativeQuery = true)
    List<AgentName> findAgentNames(@Param("agentIds") java.util.Collection<UUID> agentIds);
}
