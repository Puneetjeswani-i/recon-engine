package com.recon.recon.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.banksim.BankCsv;
import com.recon.banksim.BankFileGenerator;
import com.recon.banksim.LedgerTxn;
import com.recon.banksim.LedgerTxn.Kind;
import com.recon.banksim.MessConfig;
import com.recon.recon.matching.ReconRunService;
import com.recon.recon.settlement.SettlementImporter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.PGConnection;
import org.springframework.batch.core.BatchStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * M12: how long does recon take on a million transactions, and where does the time go?
 * Slow, so it only runs when asked:
 * {@code ./mvnw -pl recon-service test -Dtest=ReconPerformance -Dperf=true [-Dperf.txns=1000000]}
 * Writes target/perf/report.txt.
 *
 * <p>Our side is bulk-loaded with COPY (the ledger and Kafka are not what we measure here); the bank side goes
 * through the real import; then the real recon run, twice (the second with a warm JVM and database cache).
 */
@SpringBootTest
@Testcontainers
@EnabledIfSystemProperty(named = "perf", matches = "true")
class ReconPerformance {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final LocalDate FIRST_DAY = LocalDate.of(2034, 1, 2);
    static final int DAYS = 10;
    static final List<String> PHASES = List.of("load_internal", "load_bank", "rule_EXACT", "rule_AMOUNT_DATE",
            "rule_PAYOUT", "collect_results", "save_results", "sync_breaks", "finish");

    @Autowired SettlementImporter importer;
    @Autowired ReconRunService runs;
    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;
    @Autowired MeterRegistry meters;

    @Test
    void aMillionTransactions(@TempDir Path dir) throws Exception {
        int target = Integer.getInteger("perf.txns", 1_000_000);
        StringBuilder report = new StringBuilder("recon performance, %,d transactions over %d days%n%n".formatted(target, DAYS));

        long t = System.nanoTime();
        Random random = new Random(12);
        List<LedgerTxn> txns = new ArrayList<>(target);
        while (txns.size() < target) {
            LocalDate day = FIRST_DAY.plusDays(random.nextInt(DAYS));
            String pay = "pay_" + new UUID(random.nextLong(), random.nextLong());
            long amount = 10_000 + random.nextLong(2_000_000);
            txns.add(new LedgerTxn(Kind.CAPTURE, pay, amount, day));
            if (random.nextDouble() < 0.15 && txns.size() < target) {
                txns.add(new LedgerTxn(Kind.REFUND, pay, amount / 2 + 1, day));
            }
        }
        var bank = BankFileGenerator.generate(txns, MessConfig.realistic(12));
        Path file = dir.resolve("perf-bank.csv");
        Files.writeString(file, BankCsv.write(bank.rows()));
        report.append(line("generate data (bank-sim, not recon)", t));

        t = System.nanoTime();
        copyLedgerTxns(txns);
        report.append(line("load %,d ledger txns (COPY)".formatted(txns.size()), t));

        t = System.nanoTime();
        assertThat(importer.importFile(file).status()).isEqualTo(BatchStatus.COMPLETED);
        long lines = jdbc.sql("SELECT count(*) FROM settlement_lines").query(Long.class).single();
        report.append(line("import bank file: %,d lines (Spring Batch)".formatted(lines), t));

        for (int i = 1; i <= 2; i++) {
            meters.find("recon.run.phase").timers().forEach(meters::remove);
            t = System.nanoTime();
            long run = runs.run(FIRST_DAY, FIRST_DAY.plusDays(DAYS - 1));
            report.append(line("RECON RUN " + i + " (run " + run + ")", t));
            for (String phase : PHASES) {
                Timer timer = meters.find("recon.run.phase").tag("phase", phase).timer();
                if (timer != null) {
                    report.append("      %-28s %,8d ms%n".formatted(phase, (long) timer.totalTime(TimeUnit.MILLISECONDS)));
                }
            }
        }
        report.append("%nresults rows: %,d   open breaks: %,d%n".formatted(
                jdbc.sql("SELECT count(*) FROM match_results").query(Long.class).single(),
                jdbc.sql("SELECT count(*) FROM breaks WHERE status = 'OPEN'").query(Long.class).single()));

        Path out = Path.of("target", "perf");
        Files.createDirectories(out);
        Files.writeString(out.resolve("report.txt"), report);
        System.out.println(report);
    }

    private void copyLedgerTxns(List<LedgerTxn> txns) throws Exception {
        StringBuilder csv = new StringBuilder(txns.size() * 90);
        long id = 1;
        for (LedgerTxn x : txns) {
            csv.append(id++).append(',').append(UUID.randomUUID()).append(',').append(x.paymentId()).append(',')
                    .append(x.kind().name()).append(',').append(x.amount()).append(",INR,").append(x.txnDate()).append('\n');
        }
        try (var c = dataSource.getConnection()) {
            c.unwrap(PGConnection.class).getCopyAPI().copyIn(
                    "COPY ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date) FROM STDIN WITH (FORMAT csv)",
                    new StringReader(csv.toString()));
        }
    }

    private static String line(String what, long startNanos) {
        return "%-48s %,9d ms%n".formatted(what, (System.nanoTime() - startNanos) / 1_000_000);
    }
}
