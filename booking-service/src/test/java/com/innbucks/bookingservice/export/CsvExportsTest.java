package com.innbucks.bookingservice.export;

import com.innbucks.bookingservice.exception.ApiProblemException;
import com.innbucks.bookingservice.export.CsvExports.Export;
import com.innbucks.bookingservice.security.JwtAuthDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A download is whole or an error, a few run at a time, and nothing is left on the disk. */
class CsvExportsTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final CsvExports exports = new CsvExports(2, meters);

    private static Authentication account(String name) {
        var auth = new UsernamePasswordAuthenticationToken(name, null);
        auth.setDetails(new JwtAuthDetails(name, null, UUID.nameUUIDFromBytes(name.getBytes()), null, "A", "B"));
        return auth;
    }

    private double count(String outcome) {
        return meters.get("booking.csv_export").tag("export", "bookings").tag("outcome", outcome).counter().count();
    }

    private static long temporaryFiles() throws IOException {
        long files = 0;
        try (DirectoryStream<Path> found = Files.newDirectoryStream(Path.of(System.getProperty("java.io.tmpdir")),
                "export-*.csv")) {
            for (Path ignored : found) {
                files++;
            }
        }
        return files;
    }

    @Test
    void aDownload_isTheWholeFile_withItsNameAndLength() throws Exception {
        long before = temporaryFiles();
        MockHttpServletResponse response = new MockHttpServletResponse();

        exports.send(Export.BOOKINGS, account("alice"), "bookings.csv", out -> {
            out.append("name\n");
            for (int i = 0; i < 20_000; i++) {
                out.append("Tariro Ncube – ").append(String.valueOf(i)).append('\n');
            }
        }, response);

        byte[] sent = response.getContentAsByteArray();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("text/csv");
        assertThat(response.getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"bookings.csv\"");
        assertThat(response.getContentLengthLong()).isEqualTo(sent.length);
        assertThat(new String(sent, StandardCharsets.UTF_8)).startsWith("name\nTariro Ncube – 0\n")
                .endsWith("Tariro Ncube – 19999\n").hasLineCount(20_001);
        assertThat(temporaryFiles()).isEqualTo(before);
        assertThat(count("completed")).isEqualTo(1);
    }

    @Test
    void oneThatFailsHalfWay_sendsNothing_andGivesItsPlaceBack() throws Exception {
        long before = temporaryFiles();
        for (int i = 0; i < 3; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            assertThatThrownBy(() -> exports.send(Export.BOOKINGS, account("alice"), "bookings.csv", out -> {
                out.append("name\n".repeat(50_000));
                throw new IllegalStateException("the database went away");
            }, response)).isInstanceOf(IllegalStateException.class).hasMessage("the database went away");
            assertUntouched(response);
        }
        assertThatThrownBy(() -> exports.send(Export.BOOKINGS, account("alice"), "bookings.csv", out -> {
            throw new IOException("no space left on device");
        }, new MockHttpServletResponse())).as("answered as any other error").isInstanceOf(UncheckedIOException.class);

        assertThat(count("failed")).isEqualTo(4);
        assertThat(count("completed")).isZero();
        assertThat(temporaryFiles()).isEqualTo(before);
    }

    @Test
    void aRefusalOfWhatWasAskedFor_isCountedApart() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThatThrownBy(() -> exports.send(Export.BOOKINGS, account("alice"), "bookings.csv", out -> {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "EXPORT_TOO_LARGE", "Too large");
        }, response)).isInstanceOf(ApiProblemException.class);
        assertUntouched(response);
        assertThat(count("refused")).isEqualTo(1);
        assertThat(count("failed")).isZero();
    }

    private static void assertUntouched(MockHttpServletResponse response) {
        assertThat(response.isCommitted()).isFalse();
        assertThat(response.getContentAsByteArray()).isEmpty();
        assertThat(response.getHeaderNames()).isEmpty();
    }

    @Test
    void anAccountRunsOneAtATime_andAFewRunAtOnce() throws Exception {
        CountDownLatch bothRunning = new CountDownLatch(2);
        CountDownLatch finish = new CountDownLatch(1);
        CsvExports.Lines slow = out -> {
            out.append("name\n");
            bothRunning.countDown();
            try {
                finish.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            Future<?> alice = threads.submit(() -> exports.send(Export.BOOKINGS, account("alice"), "a.csv", slow,
                    new MockHttpServletResponse()));
            Future<?> bob = threads.submit(() -> exports.send(Export.BOOKINGS, account("bob"), "b.csv", slow,
                    new MockHttpServletResponse()));
            assertThat(bothRunning.await(20, TimeUnit.SECONDS)).isTrue();

            // Alice's second, and a third account's first: neither waits, neither reads anything.
            for (String name : new String[] {"alice", "chipo"}) {
                assertThatThrownBy(() -> exports.send(Export.BOOKINGS, account(name), "c.csv", out -> {
                    throw new AssertionError("nothing is read for a refused export");
                }, new MockHttpServletResponse())).isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(e.getMessage()).isEqualTo(
                            "An export is already running. Please wait for it to finish, then try again.");
                    assertThat(e.data()).containsEntry("errorCode", "EXPORT_BUSY")
                            .containsEntry("retryAfterSeconds", 30);
                });
            }
            finish.countDown();
            alice.get(20, TimeUnit.SECONDS);
            bob.get(20, TimeUnit.SECONDS);
        } finally {
            finish.countDown();
        }
        assertThat(count("busy")).isEqualTo(2);

        // Once they are done, everyone's next one runs.
        for (String name : new String[] {"alice", "chipo"}) {
            exports.send(Export.BOOKINGS, account(name), "d.csv", out -> out.append("name\n"),
                    new MockHttpServletResponse());
        }
        assertThat(count("completed")).isEqualTo(4);
    }

    @Test
    void aClientThatLeavesHalfWay_isNoError() {
        MockHttpServletResponse gone = new MockHttpServletResponse() {
            @Override
            public ServletOutputStream getOutputStream() {
                return new ServletOutputStream() {
                    @Override
                    public void write(int b) throws IOException {
                        throw new IOException("Broken pipe");
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public void setWriteListener(WriteListener listener) {
                        // Written in one go.
                    }
                };
            }
        };
        exports.send(Export.BOOKINGS, account("alice"), "bookings.csv", out -> out.append("name\n"), gone);
        assertThat(count("failed")).isZero();
    }

    @Test
    void everySeriesStartsAtZero_andAGateWithNoPlaceDoesNotStart() {
        for (String outcome : new String[] {"completed", "refused", "busy", "failed"}) {
            assertThat(count(outcome)).isZero();
        }
        assertThatThrownBy(() -> new CsvExports(0, meters)).isInstanceOf(IllegalArgumentException.class);
    }
}
