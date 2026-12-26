package com.innbucks.bookingservice.export;

import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.security.AuthenticatedCaller;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Sends the CSV downloads whose size follows the sales: a few at a time, and
 * whole or not at all.
 *
 * <p><b>A few at a time.</b> At most {@code max-concurrent} per pod and one per
 * account. Past either, 429 {@code EXPORT_BUSY} before anything is read; an
 * export never waits for a place, which would hold its request's thread.
 *
 * <p><b>Whole or not at all.</b> The rows are written to a temporary file
 * first, and the answer starts once the last one is in it. So the file never
 * sits in the heap, and one that fails half way is the ordinary JSON error: a
 * download cut short looks exactly like a complete one to whoever opens it.
 *
 * <p>Counted on {@code booking.csv_export{export,outcome}}, every series at 0
 * from the start: {@code completed}, {@code refused} (what was asked for is too
 * large), {@code busy}, {@code failed}.
 */
@Slf4j
@Component
public class CsvExports {

    public static final String METRIC = "booking.csv_export";

    /** {@code data.errorCode}: too many exports are running, or one of this account's already is. */
    public static final String EXPORT_BUSY = "EXPORT_BUSY";
    static final String BUSY_MESSAGE =
            "An export is already running. Please wait for it to finish, then try again.";
    static final int RETRY_AFTER_SECONDS = 30;

    /** What is exported; the {@code export} tag. */
    public enum Export {
        BOOKINGS, GUEST_LIST;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    enum Outcome {
        COMPLETED, REFUSED, BUSY, FAILED;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Writes the file's lines, header first. */
    @FunctionalInterface
    public interface Lines {
        void writeTo(Appendable out) throws IOException;
    }

    private final Semaphore places;
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private final Map<Export, Map<Outcome, Counter>> counters = new EnumMap<>(Export.class);

    public CsvExports(@Value("${app.booking.csv-export.max-concurrent:2}") int maxConcurrent, MeterRegistry meters) {
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("app.booking.csv-export.max-concurrent must be at least 1");
        }
        this.places = new Semaphore(maxConcurrent);
        for (Export export : Export.values()) {
            Map<Outcome, Counter> byOutcome = new EnumMap<>(Outcome.class);
            for (Outcome outcome : Outcome.values()) {
                byOutcome.put(outcome, Counter.builder(METRIC)
                        .description("CSV downloads, by what became of them")
                        .tag("export", export.tag())
                        .tag("outcome", outcome.tag())
                        .register(meters));
            }
            counters.put(export, byOutcome);
        }
    }

    /**
     * Sends {@code lines} as a download named {@code filename}. Until the file
     * is complete the response is untouched, so whatever {@code lines} throws
     * is answered as any other error.
     *
     * @throws ApiProblemException 429 {@link #EXPORT_BUSY}
     */
    public void send(Export export, Authentication caller, String filename, Lines lines,
                     HttpServletResponse response) {
        String account = account(caller);
        if (!running.add(account)) {
            throw busy(export, "one of this account's is running");
        }
        try {
            if (!places.tryAcquire()) {
                throw busy(export, "every place is taken");
            }
            Outcome outcome = Outcome.FAILED;
            try (FileChannel file = temporaryFile()) {
                Writer out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(file),
                        StandardCharsets.UTF_8));
                lines.writeTo(out);
                out.flush();
                download(file, filename, response);
                outcome = Outcome.COMPLETED;
            } catch (ApiProblemException e) {
                outcome = Outcome.REFUSED;
                throw e;
            } catch (IOException e) {
                throw new UncheckedIOException("CSV export " + export.tag() + " failed", e);
            } finally {
                count(export, outcome);
                places.release();
            }
        } finally {
            running.remove(account);
        }
    }

    private static void download(FileChannel file, String filename, HttpServletResponse response) throws IOException {
        response.setContentType("text/csv");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"");
        response.setContentLengthLong(file.size());
        file.position(0);
        InputStream in = Channels.newInputStream(file);
        OutputStream out = response.getOutputStream();
        byte[] block = new byte[16 * 1024];
        for (int read = in.read(block); read >= 0; read = in.read(block)) {
            try {
                out.write(block, 0, read);
            } catch (IOException e) {
                // Nobody is left to tell.
                log.info("CSV download {} was abandoned by the client", filename);
                return;
            }
        }
    }

    /**
     * A file that is gone once closed. On Linux its name is removed as soon as
     * it is open, so a pod killed half way leaves nothing behind.
     */
    private static FileChannel temporaryFile() throws IOException {
        Path file = Files.createTempFile("export-", ".csv");
        try {
            return FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE,
                    StandardOpenOption.DELETE_ON_CLOSE);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(file);
            throw e;
        }
    }

    private ApiProblemException busy(Export export, String why) {
        count(export, Outcome.BUSY);
        log.info("CSV export {} refused: {}", export.tag(), why);
        return new ApiProblemException(HttpStatus.TOO_MANY_REQUESTS, EXPORT_BUSY, BUSY_MESSAGE,
                Map.of("retryAfterSeconds", RETRY_AFTER_SECONDS));
    }

    private void count(Export export, Outcome outcome) {
        counters.get(export).get(outcome).increment();
    }

    /** The account an export is counted against: the token's user, else its subject. */
    private static String account(Authentication caller) {
        UUID user = AuthenticatedCaller.userUuid(caller);
        return user != null ? user.toString() : String.valueOf(caller == null ? null : caller.getName());
    }
}
