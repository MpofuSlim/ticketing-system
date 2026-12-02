package com.innbucks.bookingservice.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "booking_items")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BookingItem {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    // LAZY (a bare @ManyToOne is EAGER). Paths that read the parent fetch it:
    // findByTicketNumberWithBooking / findBy*WithBooking JOIN FETCH it, and
    // items reached through Booking.items resolve to the already-loaded
    // booking. Excluded from Lombok's equals/hashCode/toString — see
    // Booking.items.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "booking_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private Booking booking;

    @Column(nullable = false)
    private UUID seatId;

    @Column(nullable = false)
    private UUID categoryId;

    @Column(nullable = false)
    private String rowLabel;

    @Column(nullable = false)
    private Integer seatNumber;

    @Column(nullable = false)
    private String categoryName;

    /** What was paid for this ticket: its tier's (or the full) price, less {@link #discountAmount}. */
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal priceAtBooking;

    /** The promo code's discount on this ticket (V27); null when none applied. */
    @Column(name = "discount_amount", precision = 10, scale = 2)
    private BigDecimal discountAmount;

    /**
     * The seat-service price tier this ticket was sold at (V26), null at the
     * category's full price. Counted under the category's stock lock to close
     * a tier after its quantity; see {@code PriceTierAllocator}.
     */
    @Column(name = "price_tier_id")
    private java.util.UUID priceTierId;

    /** The tier's name when the ticket was sold, kept if the tier is renamed or deleted. */
    @Column(name = "price_tier_name", length = 60)
    private String priceTierName;

    // The QR payload a gate scanner validates — an entry credential, unique
    // per ticket. Minted by BookingReferences as yyyyMMdd-XXXXX-XXXXX (UTC
    // date, ten Crockford base32 symbols, e.g. 20260419-7KQ4M-9XZ2B); tickets
    // issued before that carry the legacy yyyyMMdd-DDDDDL (e.g. 20260419-48291X)
    // and stay valid forever. Shapes: common's TicketNumbers.
    @Column(nullable = false, unique = true)
    private String ticketNumber;

    /**
     * The key of this ticket's own public page and QR image (V31): what its
     * holder's message links to, and the QR image URL in every message and
     * on the buyer's page. Random
     * ({@link com.innbucks.bookingservice.service.LinkTokens}), set at insert,
     * never changed. Never on a staff view, a public view keyed by id, a log
     * line or an S2S payload; {@code bookingItemId} is what those carry.
     */
    @Column(name = "link_token", nullable = false, unique = true, length = 32, updatable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private String linkToken;

    /**
     * OPTIONAL named attendee for THIS ticket — who will actually present it
     * at the gate when the buyer is bringing others. All three null = the
     * ticket is the purchaser's own (the common case; a one-ticket booking
     * never needs these). When a phone and/or email is given, this ticket's
     * QR / confirmation is ALSO delivered to that person directly, so each
     * guest arrives with their own scannable ticket on their own phone
     * rather than depending on the buyer forwarding a screenshot.
     *
     * <p>{@code attendeePhone} is stored in E.164 — the controller validates
     * and canonicalises it exactly as it does the purchaser's number, so the
     * delivery path never hands the WhatsApp gateway a malformed MSISDN.
     * (V22)
     */
    @Column(name = "attendee_name")
    private String attendeeName;

    @Column(name = "attendee_email")
    private String attendeeEmail;

    @Column(name = "attendee_phone")
    private String attendeePhone;

    /**
     * The add-ons bought with this ticket (V33), name and price as bought.
     * Empty when none (stored as NULL). Counted against each add-on's limit
     * while the booking is not CANCELLED. Not sensitive: on the ticket, the
     * guest list and the gate scan.
     */
    @Convert(converter = BookingAddOnsConverter.class)
    @Column(name = "add_ons", columnDefinition = "TEXT", updatable = false)
    @Builder.Default
    private java.util.List<com.innbucks.bookingservice.dto.BookingAddOnDTO> addOns = java.util.List.of();

    /**
     * The ticket's assigned number (V34), e.g. "T014", and what it is called,
     * e.g. "Bib": given when the ticket is PAID for, from its category's series
     * ({@code TicketNumberAssigner}), and never changed. Null when its category
     * numbers nothing or it is not paid yet. Written only by one native,
     * guarded UPDATE, so a stale entity save can never write it, or clear it.
     * A label, not a credential: the gate admits on {@link #ticketNumber}.
     */
    @Column(name = "assigned_number", length = 32, insertable = false, updatable = false)
    private String assignedNumber;

    @Column(name = "number_label", length = 20, insertable = false, updatable = false)
    private String numberLabel;

    /**
     * This ticket's answers to the organizer's booking questions (V32),
     * encrypted: {@code BookingAnswersCipher} ciphertext of a JSON array of
     * {questionId, label, type, value}. Null when nothing was answered, and
     * after the answers were deleted (the event's end + 90 days). Never logged,
     * never on a public view, a message, a scan or an S2S payload.
     */
    // Insert-only for JPA (the retention job deletes with one UPDATE): a stale
    // item saved later must not write deleted answers back.
    @Column(name = "answers", columnDefinition = "TEXT", updatable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private String answersCiphertext;

    /**
     * Where a ticket of an event sold on a seating plan sits (V41, TIC-40):
     * the plan block it was sold from, the map section, and the seat or unit
     * it holds ({@code N1:A:12}, {@code VIP:T4}). The seat key is null for a
     * ticket sold by count (standing, or unreserved seating). All three are
     * null for every category ticket. Written once, at the sale: a release
     * and a resurrect read them, nothing changes them.
     */
    @Column(name = "seating_block_id", updatable = false)
    private UUID seatingBlockId;

    @Column(name = "seating_section", length = 40, updatable = false)
    private String seatingSection;

    @Column(name = "seat_key", length = 120, updatable = false)
    private String seatKey;

    /**
     * Where a ticket sold on a vehicle's plan sits, as printed: "Seat 12",
     * "Upper deck, Seat 12" (V45, TIC-74); or a venue seat whose section names
     * its stand or tier, "East Stand, Upper, Section N1, Row A, Seat 12" (V47,
     * TIC-139). Written once at the sale; null on every other ticket, which
     * prints its place from the key.
     */
    @Column(name = "seat_label", length = 400, updatable = false)
    private String seatLabel;

    /**
     * The gates that serve this seated ticket's section (V42, TIC-43), as the
     * approved map named them at the sale. Empty when the map names none, and
     * on every category ticket. Written once: a ticket keeps saying what it
     * said when it was sold.
     */
    @Convert(converter = SeatingGatesConverter.class)
    @Column(name = "seating_gates", columnDefinition = "TEXT", updatable = false)
    @Builder.Default
    private java.util.List<com.innbucks.bookingservice.dto.SeatingGateDTO> seatingGates = java.util.List.of();

    /**
     * The gates to enter by, in words, e.g. "Gate 3" or "North Gate or gate
     * G4"; null when the ticket names none (V42).
     */
    public String gateText() {
        if (seatingGates == null || seatingGates.isEmpty()) {
            return null;
        }
        return seatingGates.stream().map(com.innbucks.bookingservice.dto.SeatingGateDTO::label)
                .collect(java.util.stream.Collectors.joining(" or "));
    }

    /**
     * The fare this ticket was bought at (V46, TIC-75): CHILD, CONCESSION,
     * DISABILITY or INFANT; null at the standard fare. Written once.
     */
    @Column(name = "fare_type", length = 20, updatable = false)
    private String fareType;

    /** The fare's name as the organizer wrote it at the sale, e.g. "Child"; null at the standard fare. */
    @Column(name = "fare_name", length = 40, updatable = false)
    private String fareName;

    /**
     * False only for an infant on a lap (V46): a ticket of its own, with its
     * own QR, that takes no seat and no place in the category's stock. Every
     * count of places skips it ({@link #takesPlace()}).
     */
    @Column(name = "takes_place", nullable = false, updatable = false)
    @Builder.Default
    private boolean placeTaken = true;

    /** The fare type of an infant on a lap. */
    public static final String INFANT_FARE = "INFANT";

    /** Whether this ticket takes a seat or a place in its category's stock (false for an infant on a lap). */
    public boolean takesPlace() {
        return placeTaken;
    }

    /** A ticket sold on a seating plan (V41). */
    public boolean isSeated() {
        return seatingBlockId != null;
    }

    /**
     * Where the ticket sits, as a ticket page or email prints it: "Section N1,
     * Row A, Seat 12", "Section VIP, T4" (a unit), or "Section N1" (sold by
     * count); a vehicle ticket prints the label kept at the sale ("Seat 12"). A category ticket keeps the line it always had ("Row GA, Seat 1"),
     * and null when it has neither. {@link #seatNumber} stays the ticket's
     * place in the request on every ticket (numbering sorts by it); the seat's
     * own number is in {@link #seatKey}.
     */
    public String placeText() {
        if (!placeTaken) {
            return "On a lap";
        }
        if (isSeated()) {
            if (seatLabel != null && !seatLabel.isBlank()) {
                return seatLabel;
            }
            if (seatKey == null) {
                return "Section " + seatingSection;
            }
            String[] parts = seatKey.split(":", -1);
            if (parts.length == 3) {
                return "Section " + parts[0] + ", Row " + parts[1] + ", Seat " + parts[2];
            }
            if (parts.length == 2) {
                return "Section " + parts[0] + ", " + parts[1];
            }
            return "Section " + seatingSection + ", " + seatKey;
        }
        if (rowLabel == null && seatNumber == null) {
            return null;
        }
        return "Row " + (rowLabel == null ? "-" : rowLabel) + ", Seat " + (seatNumber == null ? "-" : seatNumber);
    }

    /**
     * The person this ticket is for, as the gate/ticket should show it: the
     * named attendee when there is one, otherwise the purchaser. Null only for
     * pre-V22 rows whose booking carries no name.
     */
    public String holderName() {
        if (attendeeName != null && !attendeeName.isBlank()) {
            return attendeeName;
        }
        return booking == null ? null : booking.getCustomerName();
    }

    /**
     * The ticket type as a ticket or receipt prints it: the category, and the
     * price tier it was sold at (seat-service V9), e.g. "VIP (Early bird)".
     * Just the category at the full price; null only when neither is known.
     * A ticket bought at a fare (V46) names it after the category: "VIP,
     * Child (Early bird)", "Standard, Infant on a lap".
     * Plain ASCII: it goes into plain-text email, and the notification API has
     * refused typographic characters before.
     */
    public String ticketTypeLabel() {
        boolean hasFare = fareName != null && !fareName.isBlank();
        String type = categoryName != null && !categoryName.isBlank()
                ? (hasFare ? categoryName + ", " + fareName : categoryName)
                : (hasFare ? fareName : null);
        boolean hasTier = priceTierName != null && !priceTierName.isBlank();
        if (type != null && hasTier) {
            return type + " (" + priceTierName + ")";
        }
        return type != null ? type : (hasTier ? priceTierName : null);
    }

    /** True when at least one attendee contact (phone or email) is present. */
    public boolean hasAttendeeContact() {
        return (attendeePhone != null && !attendeePhone.isBlank())
                || (attendeeEmail != null && !attendeeEmail.isBlank());
    }

    // Denormalised "is this row still locking the seat?" — true while the
    // parent booking is PENDING/CONFIRMED, false when CANCELLED. Kept in
    // sync by a Postgres AFTER UPDATE trigger on bookings (see migration
    // V5) so application code can't forget. The partial unique index
    // `uq_active_booking_item_per_seat` enforces "at most one active
    // booking_item per seat_id" — closing the seat-pick race in
    // createBooking where two bookers' cross-checks could each see the
    // seat as free.
    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = Boolean.TRUE;

    /**
     * When the ticket was scanned at the gate. Null means unredeemed —
     * single-shot per booking_item, enforced atomically by an UPDATE WHERE
     * {@code redeemed_at IS NULL}. A row whose first redeem landed is
     * forever excluded from the WHERE clause; a second scan touches 0 rows
     * and the service returns ALREADY_REDEEMED with the original
     * {@link #redeemedByName} + {@link #redeemedAt} so the rejection toast
     * still tells the gate-staff who scanned and when.
     */
    @Column(name = "redeemed_at")
    private LocalDateTime redeemedAt;

    /** Stable cross-service identifier of the user who scanned the ticket
     *  (the organizer's or the super-app scanner's {@code user_uuid}). Never updated
     *  after a successful redeem — the audit trail must not change. */
    @Column(name = "redeemed_by_user_uuid")
    private UUID redeemedByUserUuid;

    /**
     * Display name of the user who scanned the ticket, captured at redeem
     * time. Denormalised on purpose — if the scanner is later
     * soft-disabled or renamed, the rejection-toast on a second scan still
     * shows the name they were known by ("already scanned by Tariro at
     * 19:42"). That contract must survive the user-service lifecycle of
     * the scanning row.
     */
    @Column(name = "redeemed_by_name")
    private String redeemedByName;

    @PrePersist
    void assignLinkToken() {
        if (this.linkToken == null) {
            this.linkToken = com.innbucks.bookingservice.service.LinkTokens.newToken();
        }
    }

    /** The add-ons' names (V33), in the order bought; empty when none. */
    public java.util.List<String> addOnNames() {
        return addOns == null ? java.util.List.of()
                : addOns.stream().map(com.innbucks.bookingservice.dto.BookingAddOnDTO::getName).toList();
    }

    /** "Bib T014"; null when the ticket has no number. Printed on the ticket and in the emails. */
    public String numberText() {
        if (assignedNumber == null) {
            return null;
        }
        return (numberLabel == null || numberLabel.isBlank() ? "Number" : numberLabel) + " " + assignedNumber;
    }

    /** "Parking pass, Meal voucher"; null when none. Printed on the ticket and in the receipt. */
    public String addOnsLabel() {
        java.util.List<String> names = addOnNames();
        return names.isEmpty() ? null : String.join(", ", names);
    }
}
