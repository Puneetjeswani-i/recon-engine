package com.recon.ledger.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Your M2 Q2: two requests with the same key at the same moment. The database, not Java, decides the winner. */
@SpringBootTest
@Testcontainers
class IdempotencyConcurrencyTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    IdempotencyService idempotency;

    @Test
    void manySimultaneousRequestsWithTheSameKeyRunTheActionExactlyOnce() throws Exception {
        String key = UUID.randomUUID().toString();
        AtomicInteger actionRuns = new AtomicInteger();
        CountDownLatch startTogether = new CountDownLatch(1);
        int threads = 20;

        List<CompletableFuture<IdempotentResult>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                results.add(CompletableFuture.supplyAsync(() -> {
                    await(startTogether);
                    return idempotency.execute("test", key, "same-hash", () -> {
                        actionRuns.incrementAndGet();
                        sleep(200); // hold the transaction open so the others really arrive mid-flight
                        return new StoredResponse(201, "{\"entryId\":42}");
                    });
                }, pool));
            }
            startTogether.countDown(); // release all 20 at once
            CompletableFuture.allOf(results.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        }

        assertThat(actionRuns.get()).isEqualTo(1);                                       // ran ONCE
        assertThat(results).allSatisfy(r -> assertThat(r.join().response().body()).isEqualTo("{\"entryId\":42}"));
        assertThat(results.stream().filter(r -> !r.join().replayed()).count()).isEqualTo(1); // 1 original, 19 replays
    }

    @Test
    void aRetryArrivingWhileTheFirstIsStillRunningWaitsForIt() throws Exception {
        String key = UUID.randomUUID().toString();
        CountDownLatch firstIsInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            var first = CompletableFuture.supplyAsync(() -> idempotency.execute("test", key, "h", () -> {
                firstIsInside.countDown();
                await(releaseFirst); // the first request is "slow"
                return new StoredResponse(201, "first");
            }), pool);
            await(firstIsInside);

            var retry = CompletableFuture.supplyAsync(
                    () -> idempotency.execute("test", key, "h", () -> new StoredResponse(201, "SHOULD NOT RUN")), pool);

            sleep(500);
            assertThat(retry).as("retry must wait while the first request is still in progress").isNotDone();

            releaseFirst.countDown();
            assertThat(retry.get(10, TimeUnit.SECONDS).response().body()).isEqualTo("first");
            assertThat(retry.get().replayed()).isTrue();
            assertThat(first.get().replayed()).isFalse();
        }
    }

    @Test
    void ifTheFirstRequestFailsTheWaitingRetryDoesTheWorkInstead() throws Exception {
        String key = UUID.randomUUID().toString();
        CountDownLatch firstIsInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            var first = CompletableFuture.supplyAsync(() -> idempotency.execute("test", key, "h", () -> {
                firstIsInside.countDown();
                await(releaseFirst);
                throw new IllegalStateException("first request crashed");
            }), pool);
            await(firstIsInside);
            var retry = CompletableFuture.supplyAsync(
                    () -> idempotency.execute("test", key, "h", () -> new StoredResponse(201, "retry did it")), pool);

            sleep(300);
            releaseFirst.countDown(); // first rolls back → its key disappears → the waiting retry claims it

            assertThat(first).failsWithin(10, TimeUnit.SECONDS);
            assertThat(retry.get(10, TimeUnit.SECONDS).response().body()).isEqualTo("retry did it");
            assertThat(retry.get().replayed()).isFalse();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("latch timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
