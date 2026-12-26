package com.innbucks.eventservice.upload;

import com.innbucks.eventservice.exception.ApiProblemException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** How many uploads may wait, whose, and for how long. */
class UploadLineTest {

    private static final Duration LONG = Duration.ofSeconds(30);

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final CountDownLatch doorOpens = new CountDownLatch(1);

    @AfterEach
    void stop() {
        doorOpens.countDown();
        threads.shutdownNow();
    }

    /** An upload that has its turn until the door opens. */
    private Future<String> upload(UploadLine line, String account, String answer) throws Exception {
        int before = line.length();
        Future<String> upload = threads.submit(() -> line.inTurn(account, () -> {
            await(doorOpens);
            return answer;
        }));
        until(() -> line.length() > before || upload.isDone());
        return upload;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(20, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void until(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 2000 && !condition.getAsBoolean(); i++) {
            Thread.sleep(5);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static ApiProblemException refused(UploadLine line, String account) {
        return catchThrowableOfType(ApiProblemException.class, () -> line.inTurn(account, () -> {
            throw new AssertionError("a refused upload was worked on");
        }));
    }

    @Test
    void uploadsTakeTurns_inTheOrderTheyCame_soManyAtATime() throws Exception {
        UploadLine line = new UploadLine(2, 10, 10, LONG);
        AtomicInteger working = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        List<Integer> order = new ArrayList<>();
        List<Future<Integer>> uploads = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            int number = i;
            int before = line.length();
            uploads.add(threads.submit(() -> line.inTurn("a", () -> {
                most.accumulateAndGet(working.incrementAndGet(), Math::max);
                synchronized (order) {
                    order.add(number);
                }
                await(doorOpens);
                working.decrementAndGet();
                return number;
            })));
            until(() -> line.length() == before + 1);
        }
        until(() -> working.get() == 2);
        synchronized (order) {
            assertThat(order).containsExactlyInAnyOrder(0, 1);
        }
        doorOpens.countDown();
        for (int i = 0; i < 8; i++) {
            assertThat(uploads.get(i).get(20, TimeUnit.SECONDS)).isEqualTo(i);
        }
        assertThat(most.get()).isEqualTo(2);
        assertThat(line.length()).isZero();
    }

    @Test
    void whenEveryPlaceIsTaken_theNextIsToldAtOnce_andItsFileIsNeverRead() throws Exception {
        UploadLine line = new UploadLine(1, 4, 2, LONG);
        List<Future<String>> uploads = List.of(upload(line, "a", "1"), upload(line, "a", "2"),
                upload(line, "b", "3"), upload(line, "b", "4"));

        long start = System.nanoTime();
        ApiProblemException refused = refused(line, "c");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        assertThat(refused.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(refused.getErrorCode()).isEqualTo("IMAGE_BUSY");
        assertThat(refused.getMessage()).isEqualTo("Another image is being processed. Try again in a moment.");

        doorOpens.countDown();
        for (Future<String> upload : uploads) {
            upload.get(20, TimeUnit.SECONDS);
        }
        assertThat(line.inTurn("c", () -> "in")).isEqualTo("in");
    }

    @Test
    void oneAccountCannotFillTheLine_theOthersStillGetIn() throws Exception {
        UploadLine line = new UploadLine(1, 4, 2, LONG);
        upload(line, "a", "1");
        upload(line, "a", "2");

        ApiProblemException refused = refused(line, "a");
        assertThat(refused.getStatus()).as("its own uploads, so not the service's fault")
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(refused.getErrorCode()).isEqualTo("IMAGE_BUSY");
        assertThat(refused.getMessage())
                .isEqualTo("You're already uploading 2 images. Wait for one to finish, then send the next.");

        Future<String> other = upload(line, "b", "theirs");
        doorOpens.countDown();
        assertThat(other.get(20, TimeUnit.SECONDS)).isEqualTo("theirs");
    }

    @Test
    void aTurnThatDoesNotCome_isToldSo_andGivesItsPlaceUp() throws Exception {
        UploadLine line = new UploadLine(1, 4, 2, Duration.ofMillis(200));
        upload(line, "a", "1");
        assertThat(refused(line, "b").getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(line.length()).isEqualTo(1);
    }

    @Test
    void anUploadThatFails_givesItsTurnAndItsPlaceBack() {
        UploadLine line = new UploadLine(1, 1, 1, Duration.ofMillis(200));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> line.inTurn("a", () -> {
                throw new IllegalStateException("broken file");
            })).hasMessage("broken file");
        }
        assertThat(line.length()).isZero();
        assertThat(line.inTurn(null, () -> "a session with no name counts too")).isNotNull();
    }

    @Test
    void aStoppedThread_leavesTheLine() throws Exception {
        UploadLine line = new UploadLine(1, 4, 2, LONG);
        upload(line, "a", "1");
        Future<?> waiting = upload(line, "b", "2");
        waiting.cancel(true);
        until(() -> line.length() == 1);
    }

    @Test
    void theLineWeRun_leavesMostRequestThreadsToTheRestOfTheService() {
        // Tomcat has 200. Two lines (map images, banners) at their longest are 64.
        assertThat(UploadLine.PLACES).isEqualTo(32);
        assertThat(UploadLine.OF_ONE_ACCOUNT).isEqualTo(16);
        assertThat(UploadLine.PATIENCE).isEqualTo(Duration.ofSeconds(20));
    }
}
