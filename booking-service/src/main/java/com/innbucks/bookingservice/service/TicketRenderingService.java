package com.innbucks.bookingservice.service;

import com.innbucks.bookingservice.config.MarketTimeZone;
import com.innbucks.bookingservice.entity.Booking;
import com.innbucks.bookingservice.entity.BookingItem;
import com.innbucks.bookingservice.refund.BookingRefund;
import com.innbucks.bookingservice.refund.PostponementRefundService;
import com.innbucks.bookingservice.refund.RefundWording;
import com.innbucks.bookingservice.repository.BookingItemRepository;
import com.innbucks.bookingservice.repository.BookingRepository;
import com.innbucks.bookingservice.util.Money;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Renders the customer-facing ticket artifacts the notification channels link
 * to: a scannable QR PNG per ticket, a self-contained HTML ticket page for the
 * whole booking (the purchaser's), and a page with one ticket on it (a named
 * guest's). All are derived (the QR is just the ticket number encoded), so
 * nothing extra is stored.
 *
 * <p>Only <b>CONFIRMED</b> bookings render — a pending/cancelled booking must
 * never hand out a scannable ticket. Access control is the random link token
 * in the URL (V31, {@link LinkTokens}): tickets are bearer instruments, the
 * link IS the ticket, same trust model as forwarding the confirmation email.
 * The booking's token opens every ticket on it, so it goes only to the
 * purchaser; a guest gets their ticket's own token ({@link #holderTicketPath}),
 * and nothing on the guest's page names the booking.
 *
 * <p>The same pages are still served by record id until
 * {@link IdLinkPolicy} closes those routes. A page opened by id renders
 * exactly as before V31 and never embeds a token: anyone holding an id (staff,
 * a scan report, a log) could otherwise collect the token and keep the page
 * after the id routes close.
 */
@Service
@RequiredArgsConstructor
public class TicketRenderingService {

    private final BookingRepository bookingRepository;
    private final QrCodeGenerator qrCodeGenerator;
    private final BookingItemRepository bookingItemRepository;

    private volatile IdLinkPolicy idLinks = IdLinkPolicy.OPEN;

    /** The buyer's page loads in a read-only transaction of its own, closed before any remote call. */
    private TransactionTemplate readTx;

    /** Asked whether the buyer can take a postponement refund (TIC-128); none = no refund section. */
    private PostponementRefundService refundOffers;

    private MarketTimeZone marketTime = new MarketTimeZone("ZW");

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM uuuu, HH:mm", Locale.ENGLISH);

    /** The cell's currency: a booking made before V50 is in it; pages show the booking's own (TIC-180). */
    @Value("${innbucks.currency:USD}")
    private String currency = "USD";

    @Autowired(required = false)
    public void setIdLinkPolicy(IdLinkPolicy idLinks) {
        this.idLinks = Objects.requireNonNull(idLinks, "idLinks");
    }

    @Autowired(required = false)
    public void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.readTx = TransactionPhases.readOnly(transactionManager);
    }

    @Autowired(required = false)
    public void setRefundOffers(PostponementRefundService refundOffers) {
        this.refundOffers = refundOffers;
    }

    @Autowired(required = false)
    public void setMarketTime(MarketTimeZone marketTime) {
        this.marketTime = Objects.requireNonNull(marketTime, "marketTime");
    }

    // ------------------------------------------------------------------ paths
    // Every link we send is built here, from the link tokens. Never from a
    // record id: an id is on staff screens and in logs, a token only in what
    // the buyer and the holder receive.

    /** The buyer's page, every ticket's QR on it: {@code /bookings/view/{token}/tickets}. */
    public static String bookingPagePath(Booking booking) {
        return "/bookings/view/" + booking.getLinkToken() + "/tickets";
    }

    /**
     * The path of ONE ticket's page, for its holder:
     * {@code /bookings/ticket/{token}}. Nothing in it names the booking. A
     * guest's message links here, never to the booking's page, which shows
     * every ticket's QR: a guest who could reach that page could enter on
     * another guest's ticket.
     */
    public static String holderTicketPath(BookingItem item) {
        return "/bookings/ticket/" + item.getLinkToken();
    }

    /**
     * One ticket's QR image: {@code /bookings/ticket/{token}/qr.png}. The
     * image in every email and page, and the WhatsApp QR's media path. It
     * carries neither the booking id nor the ticket number.
     */
    public static String ticketQrPath(BookingItem item) {
        return holderTicketPath(item) + "/qr.png";
    }

    /**
     * The buyer's postponement refund page (TIC-128):
     * {@code /bookings/view/{token}/refund}. A GET shows what they would get
     * back and asks them to confirm; the page's form POSTs to the same path.
     */
    public static String refundPagePath(Booking booking) {
        return "/bookings/view/" + booking.getLinkToken() + "/refund";
    }

    // ------------------------------------------------------ by link token (V31)

    /**
     * The buyer's page for a CONFIRMED booking, by its link token; else empty.
     * While the buyer can take a postponement refund it also offers one
     * (TIC-128): the booking is read in a short read-only transaction, then
     * event-service is asked with none open, then the page is drawn.
     */
    public Optional<String> ticketPageHtmlByToken(String token, String publicBaseUrl) {
        if (!LinkTokens.isWellFormed(token)) {
            return Optional.empty();
        }
        Booking booking = TransactionPhases.inTransaction(readTx,
                () -> bookingRepository.findByLinkTokenWithItems(token).orElse(null));
        if (booking == null || booking.getStatus() != Booking.BookingStatus.CONFIRMED) {
            return Optional.empty();
        }
        PostponementRefundService.Offer offer = refundOffers == null ? null
                : refundOffers.offerIfAvailable(booking).orElse(null);
        String base = esc(publicBaseUrl);
        return Optional.of(renderHtml(booking, item -> base + esc(ticketQrPath(item)),
                offer == null ? null : refundSection(offer, base + esc(refundPagePath(booking)))));
    }

    /** One ticket's page for its holder, by the ticket's link token; else empty. */
    @Transactional(readOnly = true)
    public Optional<String> holderTicketPageHtmlByToken(String token, String publicBaseUrl) {
        return confirmedItemByToken(token).map(item -> renderHolderHtml(item,
                esc(publicBaseUrl) + esc(ticketQrPath(item))));
    }

    /** One ticket's QR PNG, by the ticket's link token; else empty. */
    @Transactional(readOnly = true)
    public Optional<byte[]> ticketQrPngByToken(String token) {
        return confirmedItemByToken(token)
                .map(item -> qrCodeGenerator.toPngBytes(item.getTicketNumber()));
    }

    private Optional<BookingItem> confirmedItemByToken(String token) {
        if (!LinkTokens.isWellFormed(token)) {
            return Optional.empty();
        }
        return bookingItemRepository.findByLinkTokenWithBooking(token).filter(TicketRenderingService::renderable);
    }

    // ------------------------------------------- by record id (IdLinkPolicy)

    /**
     * PNG bytes of the QR for one ticket of a CONFIRMED booking, by the
     * booking's id and the ticket number, or empty. Only links sent before
     * V31 use it; it follows {@link IdLinkPolicy} like the other id routes.
     */
    @Transactional(readOnly = true)
    public Optional<byte[]> ticketQrPng(UUID bookingId, String ticketNumber) {
        Booking booking = bookingRepository.findByIdWithItems(bookingId).orElse(null);
        if (booking == null || booking.getStatus() != Booking.BookingStatus.CONFIRMED) {
            return Optional.empty();
        }
        boolean belongs = items(booking).stream()
                .anyMatch(i -> ticketNumber != null && ticketNumber.equals(i.getTicketNumber()));
        if (!belongs || !idLinks.opensTickets(booking)) {
            return Optional.empty();
        }
        return Optional.ofNullable(qrCodeGenerator.toPngBytes(ticketNumber));
    }

    /**
     * The buyer's page by the booking's id, for a CONFIRMED booking the id
     * links still serve; else empty. Renders as before V31: its images are
     * keyed by the booking id and ticket number, never by a token.
     */
    @Transactional(readOnly = true)
    public Optional<String> ticketPageHtml(UUID bookingId, String publicBaseUrl) {
        Booking booking = bookingRepository.findByIdWithItems(bookingId).orElse(null);
        if (booking == null || booking.getStatus() != Booking.BookingStatus.CONFIRMED
                || !idLinks.opensTickets(booking)) {
            return Optional.empty();
        }
        return Optional.of(renderHtml(booking,
                item -> esc(publicBaseUrl) + "/bookings/" + booking.getId()
                        + "/tickets/" + esc(item.getTicketNumber()) + "/qr", null));
    }

    /**
     * One ticket's QR by the ticket's row id, for a CONFIRMED booking the id
     * links still serve; else empty.
     */
    @Transactional(readOnly = true)
    public Optional<byte[]> holderTicketQrPng(UUID itemId) {
        return confirmedItemById(itemId)
                .map(item -> qrCodeGenerator.toPngBytes(item.getTicketNumber()));
    }

    /**
     * One ticket's page by the ticket's row id, for a CONFIRMED booking the id
     * links still serve; else empty. Renders as before V31: its image is keyed
     * by the item id, never by a token.
     */
    @Transactional(readOnly = true)
    public Optional<String> holderTicketPageHtml(UUID itemId, String publicBaseUrl) {
        return confirmedItemById(itemId).map(item -> renderHolderHtml(item,
                esc(publicBaseUrl) + "/bookings/tickets/" + item.getId() + "/qr.png"));
    }

    private Optional<BookingItem> confirmedItemById(UUID itemId) {
        BookingItem item = itemId == null ? null : bookingItemRepository.findByIdWithBooking(itemId).orElse(null);
        if (item == null || !renderable(item) || !idLinks.opensTickets(item.getBooking())) {
            return Optional.empty();
        }
        return Optional.of(item);
    }

    private static boolean renderable(BookingItem item) {
        return item.getBooking() != null
                && item.getBooking().getStatus() == Booking.BookingStatus.CONFIRMED
                && item.getTicketNumber() != null && !item.getTicketNumber().isBlank();
    }

    // -------------------------------------------------------------- rendering

    /**
     * {@code qrSrc} gives each ticket's image URL, already escaped.
     * {@code refundSection} is HTML drawn above the tickets, or null.
     */
    private String renderHtml(Booking booking, Function<BookingItem, String> qrSrc, String refundSection) {
        StringBuilder sb = new StringBuilder(2048);
        appendHead(sb, "InnBucks Tickets — " + esc(booking.getConfirmationNumber()));
        sb.append("<h1>Your tickets are confirmed</h1>")
                .append("<p class=\"sub\">Booking ").append(esc(booking.getConfirmationNumber()))
                .append(" — show each QR at the gate.</p>");
        if (refundSection != null) {
            sb.append(refundSection);
        }

        for (BookingItem item : items(booking)) {
            appendTicket(sb, item, qrSrc.apply(item));
        }
        if (booking.getTotalAmount() != null) {
            sb.append("<p class=\"tot\">Total paid: ").append(esc(Money.display(booking.getTotalAmount(), booking.currencyOr(currency))))
                    .append("</p>");
        }
        sb.append("</div></body></html>");
        return sb.toString();
    }

    /** {@code qrSrc} is the ticket's image URL, already escaped. */
    private String renderHolderHtml(BookingItem item, String qrSrc) {
        StringBuilder sb = new StringBuilder(1536);
        appendHead(sb, "InnBucks Ticket");
        sb.append("<h1>Your ticket</h1>")
                .append("<p class=\"sub\">Show this QR at the gate.</p>");
        appendTicket(sb, item, qrSrc);
        sb.append("</div></body></html>");
        return sb.toString();
    }

    /** The page head and opening wrapper. {@code title} is already escaped. */
    private static void appendHead(StringBuilder sb, String title) {
        sb.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>").append(title).append("</title>")
                .append("<style>")
                .append("body{font-family:-apple-system,Segoe UI,Roboto,Helvetica,Arial,sans-serif;")
                .append("background:#0b1f33;color:#fff;margin:0;padding:24px}")
                .append(".wrap{max-width:480px;margin:0 auto}")
                .append("h1{font-size:20px;margin:0 0 4px}.sub{color:#cbd5e1;font-size:14px;margin:0 0 20px}")
                .append(".tkt{background:#13283f;border-radius:14px;padding:20px;margin-bottom:16px;text-align:center}")
                .append(".tkt img{width:220px;height:220px;background:#fff;padding:10px;border-radius:10px}")
                .append(".who{color:#e2e8f0;font-size:15px;margin-top:10px}")
                .append(".cat{font-weight:600;font-size:16px;margin:12px 0 2px}")
                .append(".seat{color:#cbd5e1;font-size:14px}")
                .append(".tn{font-family:monospace;font-size:13px;color:#93c5fd;margin-top:6px}")
                .append(".tot{color:#cbd5e1;font-size:14px;text-align:center;margin-top:8px}")
                .append(".rf{background:#3b2a10;border:1px solid #f59e0b;border-radius:14px;padding:18px;")
                .append("margin-bottom:16px}.rf h2{font-size:17px;margin:0 0 6px}.rf p{margin:0 0 12px;")
                .append("color:#fde68a;font-size:14px;line-height:1.4}")
                .append(".btn{display:inline-block;background:#f59e0b;color:#0b1f33;font-weight:600;")
                .append("font-size:15px;border:0;border-radius:10px;padding:12px 18px;text-decoration:none;")
                .append("cursor:pointer}.lnk{display:inline-block;color:#93c5fd;margin-top:14px;font-size:14px}")
                .append(".msg{background:#13283f;border-radius:14px;padding:20px;font-size:15px;line-height:1.45}")
                .append("</style></head><body><div class=\"wrap\">");
    }

    /** One ticket's card. {@code qrSrc} is already escaped. */
    private static void appendTicket(StringBuilder sb, BookingItem item, String qrSrc) {
        String tn = item.getTicketNumber();
        sb.append("<div class=\"tkt\">")
                .append("<img alt=\"QR for ticket ").append(esc(tn)).append("\" src=\"")
                .append(qrSrc).append("\">");
        // Who holds this ticket (V22): the named attendee, else the buyer.
        String holder = item.holderName();
        if (holder != null && !holder.isBlank()) {
            sb.append("<div class=\"who\">Ticket for ").append(esc(holder)).append("</div>");
        }
        sb.append("<div class=\"cat\">").append(esc(nullSafe(item.ticketTypeLabel(), "Ticket"))).append("</div>");
        // Add-ons bought with this ticket (V33): what the holder shows at the car park or bar.
        if (item.addOnsLabel() != null) {
            sb.append("<div class=\"seat\">With ").append(esc(item.addOnsLabel())).append("</div>");
        }
        // Its assigned number (V34), e.g. the bib a runner wears: a label, not the entry credential.
        if (item.numberText() != null) {
            sb.append("<div class=\"cat\">").append(esc(item.numberText())).append("</div>");
        }
        if (item.placeText() != null) {
            sb.append("<div class=\"seat\">").append(esc(item.placeText())).append("</div>");
        }
        // The gates that serve a seated ticket's section (V42): where to go in.
        if (item.gateText() != null) {
            sb.append("<div class=\"seat\">Enter by ").append(esc(item.gateText())).append("</div>");
        }
        sb.append("<div class=\"tn\">").append(esc(tn)).append("</div></div>");
    }

    /**
     * Email-safe HTML (inline styles, table-free, hosted QR image URLs) for the
     * confirmation email body. Pure render over an already-loaded booking — the
     * caller (the confirm listener) holds the read tx, so {@code items} are
     * initialised. Gmail/Outlook strip &lt;style&gt; blocks and data-URIs, hence
     * inline styles + an absolute {@code <img src>} to the hosted QR endpoint.
     */
    public String confirmationEmailHtml(Booking booking, String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl;
        StringBuilder sb = new StringBuilder(2048);
        sb.append("<div style=\"font-family:Arial,Helvetica,sans-serif;max-width:480px;")
                .append("margin:0 auto;color:#0b1f33\">")
                .append("<h2 style=\"margin:0 0 4px\">Your tickets are confirmed \uD83C\uDF9F\uFE0F</h2>")
                .append("<p style=\"color:#475569;margin:0 0 18px\">Booking <b>")
                .append(esc(booking.getConfirmationNumber()))
                .append("</b> — show each QR code at the gate.</p>");
        for (BookingItem item : items(booking)) {
            String tn = item.getTicketNumber();
            sb.append("<div style=\"border:1px solid #e2e8f0;border-radius:10px;padding:16px;")
                    .append("margin:0 0 12px;text-align:center\">")
                    .append("<img width=\"200\" height=\"200\" style=\"display:block;margin:0 auto\" alt=\"QR ")
                    .append(esc(tn)).append("\" src=\"").append(esc(base))
                    .append(esc(ticketQrPath(item))).append("\">");
            String holder = item.holderName();
            if (holder != null && !holder.isBlank()) {
                sb.append("<div style=\"color:#0b1f33;margin-top:8px\">Ticket for ")
                        .append(esc(holder)).append("</div>");
            }
            sb.append("<div style=\"font-weight:bold;margin-top:8px\">")
                    .append(esc(nullSafe(item.ticketTypeLabel(), "Ticket"))).append("</div>");
            if (item.addOnsLabel() != null) {
                sb.append("<div style=\"color:#475569;font-size:14px\">With ")
                        .append(esc(item.addOnsLabel())).append("</div>");
            }
            if (item.numberText() != null) {
                sb.append("<div style=\"font-weight:bold;margin-top:4px\">")
                        .append(esc(item.numberText())).append("</div>");
            }
            if (item.placeText() != null) {
                sb.append("<div style=\"color:#475569;font-size:14px\">")
                        .append(esc(item.placeText())).append("</div>");
            }
            if (item.gateText() != null) {
                sb.append("<div style=\"color:#475569;font-size:14px\">Enter by ")
                        .append(esc(item.gateText())).append("</div>");
            }
            sb.append("<div style=\"font-family:monospace;font-size:13px;color:#2563eb;margin-top:4px\">")
                    .append(esc(tn)).append("</div></div>");
        }
        if (booking.getTotalAmount() != null) {
            sb.append("<p style=\"color:#475569\">Total paid: ")
                    .append(esc(Money.display(booking.getTotalAmount(), booking.currencyOr(currency)))).append("</p>");
        }
        sb.append("<p><a href=\"").append(esc(base)).append(esc(bookingPagePath(booking)))
                .append("\">View your tickets online</a></p></div>");
        return sb.toString();
    }

    // ------------------------------------------------ postponement refund (TIC-128)

    /** The section above the tickets: the deadline and a link to the confirm page. {@code href} is escaped. */
    private String refundSection(PostponementRefundService.Offer offer, String href) {
        return "<div class=\"rf\"><h2>Can't make the new date?</h2><p>This event has been postponed. You can "
                + "get your money back until " + esc(when(offer.refundUntilUtc())) + ".</p>"
                + "<a class=\"btn\" href=\"" + href + "\">Get a refund</a></div>";
    }

    /**
     * The confirm step: what they get back, that the tickets stop working, and
     * a form that POSTs to the same path. A GET never changes anything, so a
     * link preview or a prefetch cannot take the refund.
     */
    public String refundConfirmPageHtml(Booking booking, PostponementRefundService.Offer offer, String publicBaseUrl) {
        String base = esc(publicBaseUrl);
        StringBuilder sb = new StringBuilder(1536);
        appendHead(sb, "InnBucks refund — " + esc(booking.getConfirmationNumber()));
        sb.append("<h1>Get your money back?</h1><p class=\"sub\">Booking ")
                .append(esc(booking.getConfirmationNumber()));
        if (offer.eventTitle() != null && !offer.eventTitle().isBlank()) {
            sb.append(" for ").append(esc(offer.eventTitle()));
        }
        sb.append("</p><div class=\"rf\"><p>Your booking will be cancelled and its tickets will no longer get "
                        + "you in. This can't be undone.")
                .append(esc(RefundWording.moneyBack(offer.amount(), offer.currency(), offer.organizerPays(),
                        offer.pointsBack())))
                .append("</p><p>You can ask until ").append(esc(when(offer.refundUntilUtc()))).append(".</p>")
                .append("<form method=\"post\" action=\"").append(base).append(esc(refundPagePath(booking)))
                .append("\"><button class=\"btn\" type=\"submit\">Yes, refund my booking</button></form></div>")
                .append("<a class=\"lnk\" href=\"").append(base).append(esc(bookingPagePath(booking)))
                .append("\">No, keep my tickets</a>")
                .append("</div></body></html>");
        return sb.toString();
    }

    /** After the refund: the same words as the message we send. {@code refund} null = nothing was charged. */
    public String refundDonePageHtml(String confirmationNumber, BookingRefund refund) {
        StringBuilder sb = new StringBuilder(1024);
        appendHead(sb, "InnBucks refund — " + esc(confirmationNumber));
        sb.append("<h1>Your booking is cancelled</h1><div class=\"msg\">Booking ").append(esc(confirmationNumber))
                .append(" is cancelled, as you asked, and its tickets no longer get you in.")
                .append(esc(RefundWording.moneyBack(refund)))
                .append("</div></div></body></html>");
        return sb.toString();
    }

    /**
     * Why the refund can't be taken (the refusal's own words), with a link
     * back to the tickets when they still work. {@code booking} may be null.
     */
    public String refundRefusedPageHtml(String message, Booking booking, String publicBaseUrl) {
        StringBuilder sb = new StringBuilder(1024);
        appendHead(sb, "InnBucks refund");
        sb.append("<h1>We couldn't refund this booking</h1><div class=\"msg\">").append(esc(message))
                .append("</div>");
        if (booking != null && booking.getStatus() == Booking.BookingStatus.CONFIRMED) {
            sb.append("<a class=\"lnk\" href=\"").append(esc(publicBaseUrl)).append(esc(bookingPagePath(booking)))
                    .append("\">Back to your tickets</a>");
        }
        sb.append("</div></body></html>");
        return sb.toString();
    }

    /** A UTC instant as the market's wall clock, e.g. {@code 14 Dec 2026, 09:15}. */
    private String when(LocalDateTime utc) {
        return utc == null ? "" : WHEN.format(marketTime.atMarketFromUtc(utc));
    }

    private static List<BookingItem> items(Booking booking) {
        return booking.getItems() == null ? List.of() : booking.getItems();
    }

    private static String nullSafe(String v, String fallback) {
        return v == null || v.isBlank() ? fallback : v;
    }

    /** Minimal HTML escaping for the few booking-sourced strings we interpolate. */
    private static String esc(String v) {
        if (v == null) return "";
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
