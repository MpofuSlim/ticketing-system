package com.innbucks.bookingservice.queue;

import com.innbucks.bookingservice.dto.EventSalesWindowDTO;
import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.util.MsisdnMasking;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntFunction;

/**
 * The on-sale queue (TIC-52): a buyer joins with their phone number, waits for
 * their turn, and gets an admission pass that {@code POST /bookings} requires on
 * a queued event. Guests only (no accounts, owner decision 2026-12-03): the
 * pass is tied to the event and the phone it was given for.
 *
 * <p>Joining asks event-service (the event's live sales window) whether the
 * event has a queue. Reading one's status never does: it reads Redis only, so
 * tens of thousands of buyers polling cost no event-service or database read.
 * Tokens and passes are 128 random bits; only their SHA-256 names a Redis key,
 * so neither appears in a key a log or a dump would show.
 *
 * <p>The queue has a size ({@link QueueProperties}): one that is full refuses
 * new buyers (409 {@value #QUEUE_FULL}) and nobody who is already in it, and
 * the places whose turn is over make room for them.
 */
@Service
@Slf4j
public class QueueService {

    public static final String NO_QUEUE = "NO_QUEUE";
    public static final String QUEUE_CLOSED = "QUEUE_CLOSED";
    public static final String QUEUE_FULL = "QUEUE_FULL";
    public static final String ALREADY_IN_QUEUE = "ALREADY_IN_QUEUE";
    public static final String NOT_IN_QUEUE = "NOT_IN_QUEUE";
    public static final String QUEUE_UNAVAILABLE = "QUEUE_UNAVAILABLE";
    public static final String ADMISSION_PASS_REQUIRED = "ADMISSION_PASS_REQUIRED";
    public static final String ADMISSION_PASS_INVALID = "ADMISSION_PASS_INVALID";

    static final String NO_QUEUE_MESSAGE = "This event has no queue. Book your tickets directly.";
    static final String QUEUE_CLOSED_MESSAGE = "Tickets for this event are not on sale, so its queue is closed.";
    static final String QUEUE_FULL_MESSAGE = "The queue for this event is full right now. Please try again in a "
            + "few minutes.";
    static final String ALREADY_IN_QUEUE_MESSAGE = "This phone number is already in the queue for this event. "
            + "Carry on from the device you joined on.";
    static final String NOT_IN_QUEUE_MESSAGE = "You're not in the queue for this event. Join it again.";
    static final String UNAVAILABLE_MESSAGE = "The queue isn't answering just now. Please try again in a moment.";
    static final String PASS_REQUIRED_MESSAGE = "Tickets for this event are sold through a queue. Join it, and "
            + "book when it's your turn.";
    static final String PASS_INVALID_MESSAGE = "Your turn in the queue has ended, or this pass isn't for this "
            + "event and phone number. Join the queue again.";

    /** Why a booking on a queued event was refused; the {@code reason} tag. */
    enum Refusal { MISSING, INVALID, UNAVAILABLE }

    /** When a buyer the queue had no room for should ask again. */
    static final int FULL_RETRY_AFTER_SECONDS = 60;

    /** Places looked at in one Redis script, a few milliseconds of it. */
    static final int BATCH = 500;
    /** Scripts a run of the job spends on one event: more places than the fastest queue lets through meanwhile. */
    static final int BATCHES_A_RUN = 40;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final QueueStore store;
    private final QueueProperties settings;
    private final QueueStore.Limits limits;
    private final Clock clock;
    private final Map<String, Counter> joins = new LinkedHashMap<>();
    private final Map<Refusal, Counter> refusals = new EnumMap<>(Refusal.class);
    private final Counter admitted;

    @Autowired
    public QueueService(QueueStore store, MeterRegistry registry, QueueProperties settings) {
        this(store, registry, settings, Clock.systemUTC());
    }

    QueueService(QueueStore store, MeterRegistry registry, QueueProperties settings, Clock clock) {
        this.store = store;
        this.clock = clock;
        this.settings = settings;
        this.limits = new QueueStore.Limits(settings.maxWaiting(), settings.maxPlaces());
        for (String outcome : new String[]{"joined", "rejoined", "already_in_queue", "full"}) {
            joins.put(outcome, Counter.builder("booking.queue.join")
                    .description("Queue joins (TIC-52), by outcome").tag("outcome", outcome).register(registry));
        }
        for (Refusal reason : Refusal.values()) {
            refusals.put(reason, Counter.builder("booking.create.admission_refused")
                    .description("Bookings of a queued event refused for their admission pass (TIC-52)")
                    .tag("reason", reason.name().toLowerCase()).register(registry));
        }
        this.admitted = Counter.builder("booking.queue.admitted")
                .description("Admission passes given out (TIC-52)").register(registry);
    }

    /** Where a buyer stands: what {@code POST} and {@code GET /bookings/queue/{eventId}} answer. */
    public record Standing(String status, LocalDateTime opensAt, Long position, Long estimatedWaitSeconds,
                           Integer pollAfterSeconds, String queueToken, String admissionPass,
                           LocalDateTime passExpiresAt) {
    }

    public static final String WAITING_FOR_OPEN = "WAITING_FOR_OPEN";
    public static final String WAITING = "WAITING";
    public static final String ADMITTED = "ADMITTED";
    public static final String PASS_EXPIRED = "PASS_EXPIRED";

    /**
     * Joins the event's queue with an E.164 phone. A phone has one place: the
     * same phone with its own token gets its standing back; with no token (or
     * another) it is 409 {@value #ALREADY_IN_QUEUE}, unless that place's pass
     * has run out, when it joins again at the back. No room for a new place is
     * 409 {@value #QUEUE_FULL}. {@code window} is the event's live sales window,
     * asked by the caller.
     */
    public Standing join(UUID eventId, String phone, String presentedToken, EventSalesWindowDTO window) {
        Integer rate = window == null ? null : window.getQueueAdmitPerMinute();
        if (window == null || EventSalesWindowDTO.NOT_FOUND.equals(window.getStatus())
                || EventSalesWindowDTO.NOT_PUBLISHED.equals(window.getStatus())) {
            throw new ApiProblemException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Event not found.");
        }
        if (rate == null) {
            throw new ApiProblemException(HttpStatus.NOT_FOUND, NO_QUEUE, NO_QUEUE_MESSAGE);
        }
        String status = window.getStatus();
        if (!EventSalesWindowDTO.ON_SALE.equals(status) && !EventSalesWindowDTO.NOT_YET_ON_SALE.equals(status)
                && !EventSalesWindowDTO.SALES_PAUSED.equals(status)) {
            throw new ApiProblemException(HttpStatus.CONFLICT, QUEUE_CLOSED, QUEUE_CLOSED_MESSAGE);
        }
        long now = clock.millis();
        Long opensAt = window.getSalesStartDateTime() == null ? null
                : window.getSalesStartDateTime().toInstant(ZoneOffset.UTC).toEpochMilli();
        QueueStore.Config config = new QueueStore.Config(rate, opensAt);
        return guarded(() -> {
            String presentedHash = presentedToken == null || presentedToken.isBlank() ? null : hash(presentedToken);
            if (presentedHash != null) {
                Optional<QueueStore.Entry> own = store.entry(eventId, presentedHash);
                if (own.isPresent() && own.get().phone().equals(phone)) {
                    if (!passRanOut(own.get(), now)) {
                        joins.get("rejoined").increment();
                        return standing(eventId, presentedHash, null, own.get(), now);
                    }
                    store.forgetPhone(eventId, phone, presentedHash);
                }
            }
            Optional<String> held = store.entryOf(eventId, phone);
            if (held.isPresent() && !held.get().equals(presentedHash)) {
                Optional<QueueStore.Entry> other = store.entry(eventId, held.get());
                if (other.isPresent() && !passRanOut(other.get(), now)) {
                    joins.get("already_in_queue").increment();
                    log.info("Queue join refused, the phone already has a place eventId={} phone={}", eventId,
                            MsisdnMasking.mask(phone));
                    throw new ApiProblemException(HttpStatus.CONFLICT, ALREADY_IN_QUEUE, ALREADY_IN_QUEUE_MESSAGE);
                }
                store.forgetPhone(eventId, phone, held.get());
            }
            String token = randomToken();
            String entryHash = hash(token);
            boolean beforeOpen = opensAt != null && now < opensAt;
            Double preOpenScore = beforeOpen ? RANDOM.nextDouble() : null;
            // A place taken before the open has to be there after it.
            Duration life = beforeOpen ? settings.keyTtl().plusMillis(opensAt - now) : settings.keyTtl();
            Standing standing;
            try {
                QueueStore.Join join = store.join(eventId, phone, entryHash, preOpenScore, now, config, limits, life);
                if (join.outcome() == QueueStore.JoinOutcome.EXISTS) {
                    // Another join for the phone won the race.
                    joins.get("already_in_queue").increment();
                    throw new ApiProblemException(HttpStatus.CONFLICT, ALREADY_IN_QUEUE, ALREADY_IN_QUEUE_MESSAGE);
                }
                if (join.outcome() == QueueStore.JoinOutcome.FULL) {
                    joins.get("full").increment();
                    log.debug("Queue join refused, no room eventId={}", eventId);
                    throw new ApiProblemException(HttpStatus.CONFLICT, QUEUE_FULL, QUEUE_FULL_MESSAGE,
                            Map.of("retryAfterSeconds", FULL_RETRY_AFTER_SECONDS));
                }
                standing = standing(eventId, entryHash, token, new QueueStore.Entry(phone, null, null), now);
            } catch (ApiProblemException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                // No answer, but the place may have been taken all the same, and
                // the buyer is about to hear "try again" without its token. Give
                // it back, or their number would hold a place nobody can use.
                giveBack(eventId, phone, entryHash);
                throw ex;
            }
            joins.get("joined").increment();
            log.info("Queue joined eventId={} phone={} beforeOpen={}", eventId, MsisdnMasking.mask(phone),
                    beforeOpen);
            return standing;
        });
    }

    /** Best effort: the script follows the join on the same connection, so it lands after it. */
    private void giveBack(UUID eventId, String phone, String entryHash) {
        try {
            store.leave(eventId, phone, entryHash);
        } catch (RuntimeException ex) {
            log.warn("Queue place not given back after an unanswered join eventId={} phone={} reason={}", eventId,
                    MsisdnMasking.mask(phone), ex.getClass().getSimpleName());
        }
    }

    /** Where the holder of {@code token} stands now; gives the pass when it is their turn. Redis only. */
    public Standing status(UUID eventId, String token) {
        if (token == null || token.isBlank()) {
            throw notInQueue();
        }
        String entryHash = hash(token);
        long now = clock.millis();
        return guarded(() -> {
            QueueStore.Entry entry = store.entry(eventId, entryHash).orElseThrow(QueueService::notInQueue);
            return standing(eventId, entryHash, null, entry, now);
        });
    }

    private static ApiProblemException notInQueue() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, NOT_IN_QUEUE, NOT_IN_QUEUE_MESSAGE);
    }

    private Standing standing(UUID eventId, String entryHash, String newToken, QueueStore.Entry entry, long now) {
        if (entry.pass() != null) {
            if (entry.passExpiresAt() != null && now < entry.passExpiresAt()) {
                return new Standing(ADMITTED, null, null, null, null, newToken, entry.pass(),
                        utc(entry.passExpiresAt()));
            }
            return new Standing(PASS_EXPIRED, null, null, null, null, newToken, null, null);
        }
        QueueStore.Config config = store.config(eventId).orElse(null);
        Long opensAt = config == null ? null : config.opensAt();
        if (opensAt != null && now < opensAt) {
            long seconds = Math.max(1, (opensAt - now) / 1000);
            return new Standing(WAITING_FOR_OPEN, utc(opensAt), null, null, (int) Math.min(60, Math.max(5, seconds)),
                    newToken, null, null);
        }
        QueueStore.Place place = store.place(eventId, entryHash).orElseThrow(QueueService::notInQueue);
        long through = (long) Math.floor(place.admitted());
        if (place.rank() < through) {
            String pass = randomToken();
            long expires = now + settings.passTtl().toMillis();
            QueueStore.IssuedPass issued = store.issuePass(eventId, entryHash, entry.phone(), pass, hash(pass),
                    expires, settings.passTtl(), settings.keyTtl()).orElseThrow(QueueService::notInQueue);
            if (issued.newlyIssued()) {
                admitted.increment();
            }
            return new Standing(ADMITTED, null, null, null, null, newToken, issued.pass(), utc(issued.expiresAt()));
        }
        long position = place.rank() - through + 1;
        int rate = config == null || config.ratePerMinute() <= 0 ? 1 : config.ratePerMinute();
        long wait = (long) Math.ceil(position * 60.0 / rate);
        int poll = (int) Math.min(30, Math.max(5, wait / 10));
        return new Standing(WAITING, null, position, wait, poll, newToken, null, null);
    }

    /**
     * On a queued event, {@code POST /bookings} needs the pass its buyer was
     * given: for this event, for this phone, not run out. Missing: 403
     * {@value #ADMISSION_PASS_REQUIRED}; anything else wrong: 403
     * {@value #ADMISSION_PASS_INVALID}; Redis not answering: 503 (fails closed).
     * A pass may be used again until it runs out (a payment that failed is
     * booked again), so it bounds who books, not how often.
     */
    public void requirePass(UUID eventId, String phone, String pass) {
        if (pass == null || pass.isBlank()) {
            refusals.get(Refusal.MISSING).increment();
            throw new ApiProblemException(HttpStatus.FORBIDDEN, ADMISSION_PASS_REQUIRED, PASS_REQUIRED_MESSAGE);
        }
        Optional<QueueStore.Pass> found;
        try {
            found = store.pass(hash(pass.trim()));
        } catch (RuntimeException ex) {
            refusals.get(Refusal.UNAVAILABLE).increment();
            log.warn("Admission pass check failed, refusing the booking eventId={} reason={}", eventId,
                    ex.getClass().getSimpleName());
            throw new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, QUEUE_UNAVAILABLE, UNAVAILABLE_MESSAGE);
        }
        boolean ok = found.isPresent() && found.get().eventId().equals(eventId)
                && found.get().phone().equals(phone) && clock.millis() < found.get().expiresAt();
        if (!ok) {
            refusals.get(Refusal.INVALID).increment();
            log.info("Booking refused, admission pass not valid for it eventId={} phone={}", eventId,
                    MsisdnMasking.mask(phone));
            throw new ApiProblemException(HttpStatus.FORBIDDEN, ADMISSION_PASS_INVALID, PASS_INVALID_MESSAGE);
        }
    }

    /**
     * Moves one event's line forward and lets go of the places whose turn is
     * over (the admission job). {@code window} is the event's live sales
     * window; null = event-service did not answer, so the line holds. An event
     * that is not on sale any more, or has no queue, keeps its line for
     * {@code keep-after-close} and then nothing of it is left in Redis.
     */
    public void advance(UUID eventId, EventSalesWindowDTO window) {
        if (window == null) {
            return;
        }
        Integer rate = window.getQueueAdmitPerMinute();
        String status = window.getStatus();
        boolean live = rate != null && (EventSalesWindowDTO.ON_SALE.equals(status)
                || EventSalesWindowDTO.NOT_YET_ON_SALE.equals(status)
                || EventSalesWindowDTO.SALES_PAUSED.equals(status));
        long now = clock.millis();
        if (!live) {
            int places = stepByStep(skip -> store.close(eventId, now, settings.keepAfterClose(), BATCH,
                    settings.keyTtl()));
            if (places > 0) {
                log.info("Queue of an event that is not on sale cleared eventId={} status={} places={}", eventId,
                        status, places);
            }
            return;
        }
        Long opensAt = window.getSalesStartDateTime() == null ? null
                : window.getSalesStartDateTime().toInstant(ZoneOffset.UTC).toEpochMilli();
        boolean moving = EventSalesWindowDTO.ON_SALE.equals(status);
        store.advance(eventId, moving ? rate : 0, now, new QueueStore.Config(rate, opensAt), settings.keyTtl());
        if (moving) {
            stepByStep(skip -> store.giveUpPastTurns(eventId, now, settings.turnTtl(), skip, BATCH,
                    settings.keyTtl()));
        }
    }

    /** Runs {@code step} until it is done, or until this run has done its share; how many places went. */
    private static int stepByStep(IntFunction<QueueStore.Step> step) {
        int given = 0;
        int kept = 0;
        for (int i = 0; i < BATCHES_A_RUN; i++) {
            QueueStore.Step done = step.apply(kept);
            given += done.given();
            kept += done.kept();
            if (done.done()) {
                break;
            }
        }
        return given;
    }

    private static boolean passRanOut(QueueStore.Entry entry, long now) {
        return entry.pass() != null && entry.passExpiresAt() != null && now >= entry.passExpiresAt();
    }

    private <T> T guarded(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (ApiProblemException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Queue store failed reason={}", ex.getClass().getSimpleName());
            throw new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, QUEUE_UNAVAILABLE, UNAVAILABLE_MESSAGE);
        }
    }

    private static LocalDateTime utc(long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneOffset.UTC);
    }

    static String randomToken() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
