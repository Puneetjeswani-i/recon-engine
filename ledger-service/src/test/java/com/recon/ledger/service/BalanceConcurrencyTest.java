package com.recon.ledger.service;

import static com.recon.ledger.domain.Posting.credit;
import static com.recon.ledger.domain.Posting.debit;
import static org.assertj.core.api.Assertions.assertThat;

import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.persistence.LedgerRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.recon.ledger.idempotency.IdempotencyService;
import com.recon.ledger.idempotency.StoredResponse;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** ADR 0001 under real concurrency against a real Postgres. */
@SpringBootTest
@Testcontainers
class BalanceConcurrencyTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    LedgerService ledger;

    @Autowired
    LedgerRepository repository;

    @Autowired
    IdempotencyService idempotency;

    @Autowired
    JdbcClient jdbc;

    /**
     * ADR 0001 rule 2. Entry X writes bank then merchant, entry Y writes merchant then bank.
     * If balances were updated in posting order, X would lock bank and wait for merchant while Y locks merchant
     * and waits for bank: Postgres detects the cycle and kills one with "deadlock detected".
     * Sorting by account id means both always lock the lower id first, so there is no cycle.
     */
    @Test
    void entriesTouchingTheSameAccountsInOppositeOrderNeverDeadlock() throws Exception {
        long bank = newAccount("ASSET");
        long merchant = newAccount("LIABILITY");
        var x = JournalEntry.of("X: capture", null, List.of(debit(bank, 100, "INR"), credit(merchant, 100, "INR")));
        var y = JournalEntry.of("Y: payout", null, List.of(debit(merchant, 100, "INR"), credit(bank, 100, "INR")));

        int threads = 8;
        int entriesPerThread = 100;
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int t = 0; t < threads; t++) {
                futures.add(CompletableFuture.runAsync(() -> {
                    await(start);
                    for (int i = 0; i < entriesPerThread; i++) {
                        ledger.post(i % 2 == 0 ? x : y);
                    }
                }, pool));
            }
            start.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(120, TimeUnit.SECONDS);
        }

        // Each thread alternates X, Y, X, Y... → 8 × 50 = 400 X's and 400 Y's of 100 paise each.
        long xCount = (long) threads * entriesPerThread / 2;
        assertThat(ledger.balance(bank).totalDebits()).isEqualTo(xCount * 100);  // every X debited bank
        assertThat(ledger.balance(bank).totalCredits()).isEqualTo(xCount * 100); // every Y credited bank
        // Every capture was paid back out, so both balances end at exactly 0.
        assertThat(ledger.balance(bank).balance()).isZero();
        assertThat(ledger.balance(merchant).balance()).isZero();
        assertThat(repository.accountsWhereSnapshotDisagreesWithPostings()).isEmpty();
    }

    /**
     * M2 "Done when": 500 concurrent threads post to the same (hot) accounts; the final balance is exact.
     * Repeated 10 times: a race condition that only shows up 1 run in 5 still fails this.
     *
     * <p>Thread i posts (i + 1) paise, so the exact expected total is 1 + 2 + ... + 500 = 125,250.
     * Every amount is different, so a single lost update can't hide: any missing one changes the total.
     */
    @RepeatedTest(value = 10, name = "run {currentRepetition} of {totalRepetitions}")
    void fiveHundredConcurrentPaymentsToTheSameAccountLoseNothing(RepetitionInfo run) throws Exception {
        long bank = newAccount("ASSET");
        long fees = newAccount("REVENUE"); // a hot account, like pg_fees: every payment touches it
        long entriesBefore = jdbc.sql("SELECT count(*) FROM journal_entries").query(Long.class).single();

        int threads = 500;
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        long startedAt;
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                long paise = i + 1;
                futures.add(CompletableFuture.runAsync(() -> {
                    await(start);
                    idempotency.execute("POST /entries", UUID.randomUUID().toString(), "h", () -> {
                        long id = ledger.post(JournalEntry.of("fee", null, List.of(
                                debit(bank, paise, "INR"),
                                credit(fees, paise, "INR"))));
                        return new StoredResponse(201, "{\"entryId\":" + id + "}");
                    });
                }, pool));
            }
            startedAt = System.nanoTime();
            start.countDown(); // all 500 go at once
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(120, TimeUnit.SECONDS);
        }
        long millis = (System.nanoTime() - startedAt) / 1_000_000;

        long expected = (long) threads * (threads + 1) / 2; // 125,250
        assertThat(ledger.balance(fees).balance()).isEqualTo(expected);
        assertThat(ledger.balance(bank).balance()).isEqualTo(expected);
        assertThat(jdbc.sql("SELECT count(*) FROM journal_entries").query(Long.class).single() - entriesBefore)
                .isEqualTo(threads);
        assertThat(repository.accountsWhereSnapshotDisagreesWithPostings()).isEmpty();

        System.out.printf("M2 concurrency %s: 500 payments to one hot account in %d ms (%.0f/s), balance %d ✔%n",
                run.getCurrentRepetition() + "/" + run.getTotalRepetitions(), millis, threads * 1000.0 / millis, expected);
    }

    private long newAccount(String type) {
        return jdbc.sql("INSERT INTO accounts (code, name, type, currency) VALUES (:code, 'test', :type, 'INR') RETURNING id")
                .param("code", "test_" + UUID.randomUUID()).param("type", type)
                .query(Long.class).single();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
