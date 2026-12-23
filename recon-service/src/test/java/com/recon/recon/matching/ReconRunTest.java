package com.recon.recon.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import com.recon.recon.security.Auth;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * A run against a real database. Each test uses its own transaction dates, so tests don't see each other's data.
 * Both sides are inserted directly (the Kafka consumer and the file import have their own tests).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ReconRunTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final AtomicLong ENTRY_IDS = new AtomicLong(1);
    static final AtomicInteger DAYS = new AtomicInteger();

    @Autowired
    ReconRunService runs;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    io.micrometer.core.instrument.MeterRegistry meters;

    static LocalDate freshDay() {
        return LocalDate.of(2030, 1, 1).plusDays(DAYS.getAndIncrement() * 10L);
    }

    long ours(String payment, String kind, long amount, LocalDate day) {
        long id = ENTRY_IDS.getAndIncrement();
        jdbc.sql("""
                        INSERT INTO ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date)
                        VALUES (:id, :ev, :p, :k, :a, 'INR', :d)""")
                .param("id", id).param("ev", UUID.randomUUID()).param("p", payment).param("k", kind)
                .param("a", amount).param("d", day).update();
        return id;
    }

    long file(String status) {
        return jdbc.sql("""
                        INSERT INTO settlement_files (file_name, sha256, data_lines, status)
                        VALUES ('t.csv', :sha, 0, :s) RETURNING id""")
                .param("sha", (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""))
                .param("s", status).query(Long.class).single();
    }

    final AtomicInteger lineNumbers = new AtomicInteger(2);

    long theirs(long fileId, String payment, String type, long gross, LocalDate day) {
        return jdbc.sql("""
                        INSERT INTO settlement_lines (file_id, line_number, raw, settlement_date, utr, bank_ref, payment_id,
                                                      txn_date, type, gross, fee, gst, net)
                        VALUES (:f, :n, 'raw', :sd, 'HDFCN0000000000001', 'HDFC/000000/X', :p, :d, :t, :g, 0, 0, :g)
                        RETURNING id""")
                .param("f", fileId).param("n", lineNumbers.getAndIncrement()).param("sd", day.plusDays(1))
                .param("p", payment).param("d", day).param("t", type).param("g", gross)
                .query(Long.class).single();
    }

    List<String> results(long runId) {
        return jdbc.sql("""
                        SELECT outcome || ':' || COALESCE(payment_id, '?') || ':' || type || ':' || amount FROM match_results
                        WHERE run_id = :r ORDER BY outcome, payment_id, type, amount""")
                .param("r", runId).query(String.class).list();
    }

    @Test
    void everyTxnAndLineGetsExactlyOneOutcome() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        ours("pay_a", "CAPTURE", 100_000, day);
        theirs(f, "pay_a", "SALE", 100_000, day);
        ours("pay_b", "CAPTURE", 50_000, day);                  // bank never paid this
        theirs(f, "pay_c", "SALE", 7_000, day);                 // we never booked this
        ours("pay_d", "REFUND", 30_000, day);
        theirs(f, "pay_d", "REFUND", 30_000, day);
        theirs(f, "pay_d", "REFUND", 30_000, day);              // reported twice

        long run = runs.run(day, day);

        assertThat(results(run)).containsExactly(
                "DUPLICATE:pay_d:REFUND:30000",
                "MATCHED:pay_a:SALE:100000",
                "MATCHED:pay_d:REFUND:30000",
                "UNMATCHED_BANK:pay_c:SALE:7000",
                "UNMATCHED_INTERNAL:pay_b:SALE:50000");
        assertThat(jdbc.sql("SELECT status || ':' || internal_count || ':' || bank_count FROM recon_runs WHERE id = :r")
                .param("r", run).query(String.class).single()).isEqualTo("COMPLETED:3:4");
    }

    @Test
    void aRunReportsItsDurationMatchRateAndOutcomes() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        ours("pay_m1", "CAPTURE", 100_000, day);
        theirs(f, "pay_m1", "SALE", 100_000, day);
        ours("pay_m2", "CAPTURE", 20_000, day);
        theirs(f, "pay_m2", "SALE", 20_000, day);
        ours("pay_m3", "CAPTURE", 50_000, day);                 // bank never paid this
        theirs(f, "pay_m3x", "SALE", 7_000, day);               // we never booked this
        long runsBefore = meters.timer("recon.run.duration").count();
        double matchedBefore = meters.counter("recon.results", "outcome", "MATCHED").count();
        double unmatchedBankBefore = meters.counter("recon.results", "outcome", "UNMATCHED_BANK").count();

        runs.run(day, day);

        assertThat(meters.timer("recon.run.duration").count()).isEqualTo(runsBefore + 1);
        assertThat(meters.get("recon.match.rate").gauge().value()).isCloseTo(2.0 / 3, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(meters.counter("recon.results", "outcome", "MATCHED").count()).isEqualTo(matchedBefore + 2);
        assertThat(meters.counter("recon.results", "outcome", "UNMATCHED_BANK").count()).isEqualTo(unmatchedBankBefore + 1);
        assertThat(meters.get("recon.breaks.open").gauge().value()).isPositive();
    }

    @Test
    void oddTextSurvivesTheCopyExactly() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        String odd = "pay_\"odd,id\"";                         // a quote and a comma inside the CSV field
        ours(odd, "CAPTURE", 100_000, day);
        theirs(f, odd, "SALE", 100_000, day);
        ours("pay_e", "CAPTURE", 5_000, day);                   // never paid: rule and confidence are NULL

        long run = runs.run(day, day);

        assertThat(results(run)).containsExactly("MATCHED:" + odd + ":SALE:100000", "UNMATCHED_INTERNAL:pay_e:SALE:5000");
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM match_results
                        WHERE run_id = :r AND outcome = 'UNMATCHED_INTERNAL' AND rule IS NULL AND confidence IS NULL
                          AND settlement_line_id IS NULL""")
                .param("r", run).query(Long.class).single()).isEqualTo(1);          // NULL, not "" or 0
    }

    @Autowired
    org.springframework.transaction.PlatformTransactionManager transactions;

    @Test
    void copiedResultsRollBackWithTheRun() {
        LocalDate day = freshDay();
        ours("pay_rb", "CAPTURE", 1_000, day);
        long before = jdbc.sql("SELECT count(*) FROM match_results").query(Long.class).single();

        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            runs.run(day, day);                                  // joins this transaction, COPY included
            status.setRollbackOnly();
        });

        assertThat(jdbc.sql("SELECT count(*) FROM match_results").query(Long.class).single()).isEqualTo(before);
    }

    @Test
    void matchedRowsPointAtBothSides() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        long entry = ours("pay_e", "CAPTURE", 1_000, day);
        long line = theirs(f, "pay_e", "SALE", 1_000, day);

        long run = runs.run(day, day);

        assertThat(jdbc.sql("SELECT entry_id || '/' || settlement_line_id || '/' || rule FROM match_results WHERE run_id = :r")
                .param("r", run).query(String.class).single()).isEqualTo(entry + "/" + line + "/EXACT");
    }

    @Test
    void reversedEntriesAreNotExpectedAtTheBank() {
        LocalDate day = freshDay();
        long entry = ours("pay_f", "CAPTURE", 1_000, day);
        jdbc.sql("INSERT INTO ledger_reversals (reversed_entry_id, reversal_entry_id) VALUES (:e, :r)")
                .param("e", entry).param("r", ENTRY_IDS.getAndIncrement()).update();

        long run = runs.run(day, day);

        assertThat(results(run)).isEmpty();
    }

    @Test
    void linesFromFailedFilesAreIgnored() {
        LocalDate day = freshDay();
        long bad = file("FAILED");
        theirs(bad, "pay_g", "SALE", 1_000, day);

        long run = runs.run(day, day);

        assertThat(results(run)).isEmpty();
    }

    @Test
    void onlyTheRequestedTransactionDatesCount() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        ours("pay_h", "CAPTURE", 1_000, day.minusDays(1));
        ours("pay_i", "CAPTURE", 2_000, day);
        theirs(f, "pay_j", "SALE", 3_000, day.plusDays(1));
        ours("pay_k", "CAPTURE", 4_000, day.plusDays(2));

        long run = runs.run(day, day.plusDays(1));

        assertThat(results(run)).containsExactly("UNMATCHED_BANK:pay_j:SALE:3000", "UNMATCHED_INTERNAL:pay_i:SALE:2000");
    }

    @Test
    void aDelayedLineInALaterFileMatchesWhenTheRunIsRepeated() {
        LocalDate day = freshDay();
        ours("pay_l", "CAPTURE", 9_000, day);

        long first = runs.run(day, day);
        assertThat(results(first)).containsExactly("UNMATCHED_INTERNAL:pay_l:SALE:9000");

        long laterFile = file("COMPLETED");                     // two days later the bank catches up
        theirs(laterFile, "pay_l", "SALE", 9_000, day);
        long second = runs.run(day, day);

        assertThat(second).isNotEqualTo(first);
        assertThat(results(second)).containsExactly("MATCHED:pay_l:SALE:9000");
        assertThat(results(first)).containsExactly("UNMATCHED_INTERNAL:pay_l:SALE:9000");   // history untouched
    }

    @Test
    void aLineWithoutOurReferenceIsMatchedByAmountAndDate() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        long line = theirs(f, "pay_o", "SALE", 4_000, day.plusDays(1));
        jdbc.sql("UPDATE settlement_lines SET payment_id = NULL, bank_ref = 'HDFCREF000000042' WHERE id = :id").param("id", line).update();
        ours("pay_o", "CAPTURE", 4_000, day);

        long run = runs.run(day, day);

        assertThat(jdbc.sql("SELECT outcome || ':' || rule || ':' || confidence || ':' || settlement_line_id FROM match_results WHERE run_id = :r")
                .param("r", run).query(String.class).single()).isEqualTo("MATCHED:AMOUNT_DATE:0.70:" + line);
    }

    @Test
    void anExactMatchIsCertain() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        ours("pay_p", "CAPTURE", 4_000, day);
        theirs(f, "pay_p", "SALE", 4_000, day);

        long run = runs.run(day, day);

        assertThat(jdbc.sql("SELECT rule || ':' || confidence FROM match_results WHERE run_id = :r")
                .param("r", run).query(String.class).single()).isEqualTo("EXACT:1.00");
    }

    @Test
    void aLineTheBankDatedADayLaterMatchesAcrossThePeriodEdge() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        ours("pay_q", "CAPTURE", 6_000, day);
        theirs(f, "pay_q", "SALE", 6_000, day.plusDays(1));      // the bank's day ended at 23:00

        long runForOurDay = runs.run(day, day);
        long runForTheBanksDay = runs.run(day.plusDays(1), day.plusDays(1));

        assertThat(results(runForOurDay)).containsExactly("MATCHED:pay_q:SALE:6000");
        assertThat(results(runForTheBanksDay)).as("the match belongs to our txn's run; no false break here").isEmpty();
        assertThat(jdbc.sql("SELECT internal_count || ':' || bank_count FROM recon_runs WHERE id = :r")
                .param("r", runForTheBanksDay).query(String.class).single()).isEqualTo("0:1");
    }

    @Test
    void aDuplicateIsReportedByTheRunThatOwnsTheBankLine() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        ours("pay_r", "CAPTURE", 6_000, day);
        theirs(f, "pay_r", "SALE", 6_000, day.plusDays(1));
        theirs(f, "pay_r", "SALE", 6_000, day.plusDays(1));

        assertThat(results(runs.run(day, day))).containsExactly("MATCHED:pay_r:SALE:6000");
        assertThat(results(runs.run(day.plusDays(1), day.plusDays(1)))).containsExactly("DUPLICATE:pay_r:SALE:6000");
    }

    @Test
    void onePayoutLinePaysManyTxnsOfOneMerchant() {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        for (long amount : new long[] {1_000, 2_000, 3_000}) {
            long id = ours("pay_s" + amount, "CAPTURE", amount, day);
            jdbc.sql("UPDATE ledger_txns SET merchant_id = 'm_agg' WHERE entry_id = :id").param("id", id).update();
        }
        long line = theirs(f, "pay_ignored", "SALE", 6_000, day);
        jdbc.sql("UPDATE settlement_lines SET payment_id = NULL, merchant_id = 'm_agg', bank_ref = 'HDFC/MID/M_AGG' WHERE id = :id")
                .param("id", line).update();

        long run = runs.run(day, day);

        assertThat(jdbc.sql("""
                        SELECT outcome || ':' || rule || ':' || confidence || ':' || settlement_line_id || ':' || amount
                        FROM match_results WHERE run_id = :r ORDER BY amount""")
                .param("r", run).query(String.class).list()).containsExactly(
                "MATCHED:PAYOUT:0.95:" + line + ":1000",
                "MATCHED:PAYOUT:0.95:" + line + ":2000",
                "MATCHED:PAYOUT:0.95:" + line + ":3000");
    }

    @Test
    void periodBackwardsIsRefused() {
        LocalDate day = freshDay();
        assertThatThrownBy(() -> runs.run(day, day.minusDays(1))).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- API ----

    @Test
    void apiRunsAndSummarises() throws Exception {
        LocalDate day = freshDay();
        long f = file("COMPLETED");
        ours("pay_m", "CAPTURE", 10_000, day);
        theirs(f, "pay_m", "SALE", 10_000, day);
        ours("pay_n", "CAPTURE", 5_000, day);

        MvcTestResult created = mvc.post().with(Auth.maker()).uri("/recon-runs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"from\":\"" + day + "\",\"to\":\"" + day + "\"}").exchange();

        assertThat(created).hasStatus(HttpStatus.CREATED);
        assertThat(created).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(created).bodyJson().extractingPath("$.internalCount").isEqualTo(2);
        assertThat(created).bodyJson().extractingPath("$.outcomes.MATCHED.count").isEqualTo(1);
        assertThat(created).bodyJson().extractingPath("$.outcomes.UNMATCHED_INTERNAL.amount").isEqualTo(5_000);
        assertThat(created).bodyJson().extractingPath("$.outcomes.DUPLICATE.count").isEqualTo(0);
        assertThat(created).bodyJson().extractingPath("$.matchRatePercent").isEqualTo(50.0);
        assertThat(created).bodyJson().extractingPath("$.matchedByRule.EXACT.count").isEqualTo(1);
        assertThat(created).bodyJson().extractingPath("$.matchedByRule.EXACT.percentOfInternal").isEqualTo(50.0);

        Number id = com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8), "$.id");
        assertThat(mvc.get().with(Auth.maker()).uri("/recon-runs/{id}/results?outcome=UNMATCHED_INTERNAL", id)).hasStatusOk()
                .bodyJson().extractingPath("$[0].paymentId").isEqualTo("pay_n");
    }

    @Test
    void apiUnknownRunIs404() {
        assertThat(mvc.get().with(Auth.maker()).uri("/recon-runs/999999/summary")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void apiBadRequestsAre400() {
        assertThat(mvc.post().with(Auth.maker()).uri("/recon-runs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"from\":\"2026-12-09\",\"to\":\"2026-12-08\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.post().with(Auth.maker()).uri("/recon-runs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"from\":\"2026-12-09\"}")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.get().with(Auth.maker()).uri("/recon-runs/1/results?outcome=BOGUS")).hasStatus(HttpStatus.BAD_REQUEST);
    }
}
