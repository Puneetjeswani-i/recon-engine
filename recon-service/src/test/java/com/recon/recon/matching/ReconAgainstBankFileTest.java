package com.recon.recon.matching;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.banksim.BankConventions;
import com.recon.banksim.BankCsv;
import com.recon.banksim.BankFileGenerator;
import com.recon.banksim.BankRow;
import com.recon.banksim.InjectedIssue;
import com.recon.banksim.LedgerTxn;
import com.recon.banksim.LedgerTxn.Kind;
import com.recon.banksim.MessConfig;
import com.recon.recon.settlement.SettlementImporter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.batch.core.BatchStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * M6 "done when": the whole path on generated data. Ledger txns → the pretend bank's settlement file (bank-sim)
 * → real import (Spring Batch) → recon run. A clean file matches 100%; in a messy file every issue the bank
 * injected (its truth file) shows up as exactly the outcome it should.
 */
@SpringBootTest
@Testcontainers
class ReconAgainstBankFileTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final AtomicLong ENTRY_IDS = new AtomicLong(1);

    @Autowired
    SettlementImporter importer;

    @Autowired
    ReconRunService runs;

    @Autowired
    JdbcClient jdbc;

    @TempDir
    Path dir;

    @Test
    void cleanFileMatchesEverything() throws Exception {
        LocalDate day = monday(2031, 3);
        List<LedgerTxn> txns = ledgerDay(day, 1_000, new Random(1));
        var bank = BankFileGenerator.generate(txns, new MessConfig(0, 0, 0, 0, 0, 500, 1));
        assertThat(bank.issues()).isEmpty();
        importFile("clean.csv", bank.rows());

        long run = runs.run(day, day);

        assertThat(outcomes(run, "MATCHED")).hasSize(txns.size());
        assertThat(outcomes(run, "UNMATCHED_INTERNAL")).isEmpty();
        assertThat(outcomes(run, "UNMATCHED_BANK")).isEmpty();
        assertThat(outcomes(run, "DUPLICATE")).isEmpty();
    }

    @Test
    void everyInjectedIssueShowsUpAndDelayedRowsMatchOnceTheirFileArrives() throws Exception {
        LocalDate day = monday(2031, 6);
        List<LedgerTxn> txns = ledgerDay(day, 3_000, new Random(2));
        var bank = BankFileGenerator.generate(txns, MessConfig.exactOnly(42));
        List<String> missing = keys(bank.issues(), "MISSING");
        List<String> delayed = keys(bank.issues(), "DELAYED");
        List<String> duplicated = keys(bank.issues(), "DUPLICATE");
        assertThat(missing).as("the generator should have made a mess").isNotEmpty();
        assertThat(delayed).isNotEmpty();
        assertThat(duplicated).isNotEmpty();

        // The bank pays out in two files: T+1 has the on-time rows, the delayed ones come a day or two later.
        LocalDate tPlus1 = BankConventions.settlementDate(day, false, null);
        importFile("hdfc-t1.csv", bank.rows().stream().filter(r -> r.settlementDate().equals(tPlus1)).toList());

        long first = runs.run(day, day);

        assertThat(outcomes(first, "UNMATCHED_INTERNAL")).as("missing + not yet settled")
                .containsExactlyInAnyOrderElementsOf(plus(missing, delayed));
        assertThat(outcomes(first, "DUPLICATE")).containsExactlyInAnyOrderElementsOf(minus(duplicated, delayed));
        assertThat(outcomes(first, "UNMATCHED_BANK")).isEmpty();

        importFile("hdfc-later.csv", bank.rows().stream().filter(r -> !r.settlementDate().equals(tPlus1)).toList());

        long second = runs.run(day, day);

        assertThat(outcomes(second, "UNMATCHED_INTERNAL")).as("only the truly missing").containsExactlyInAnyOrderElementsOf(missing);
        assertThat(outcomes(second, "DUPLICATE")).containsExactlyInAnyOrderElementsOf(duplicated);
        assertThat(outcomes(second, "UNMATCHED_BANK")).isEmpty();
        assertThat(outcomes(second, "MATCHED")).hasSize(txns.size() - missing.size());
    }

    /**
     * M7 baseline: what Rule 1 alone can't explain. A mangled reference can't be paired at all; a shifted date
     * pushes the bank's line out of the run's period. Rules 2 and 3 are measured against this.
     */
    @Test
    void baselineExactOnlyCannotPlaceMangledOrShiftedLines() throws Exception {
        LocalDate day = monday(2031, 9);
        List<LedgerTxn> txns = ledgerDay(day, 3_000, new Random(3));
        var bank = BankFileGenerator.generate(txns, MessConfig.realistic(7));
        List<String> missing = keys(bank.issues(), "MISSING");
        List<String> mangled = keys(bank.issues(), "MANGLED_REF");
        List<String> shifted = keys(bank.issues(), "DATE_SHIFTED");
        List<String> duplicated = keys(bank.issues(), "DUPLICATE");
        assertThat(mangled).isNotEmpty();
        assertThat(shifted).isNotEmpty();
        importFile("hdfc-all.csv", bank.rows());        // every payout file has arrived

        long run = runs.run(day, day);

        List<String> lost = union(mangled, shifted);    // a txn both mangled and shifted is one txn
        assertThat(outcomes(run, "UNMATCHED_INTERNAL")).containsExactlyInAnyOrderElementsOf(plus(missing, lost));
        assertThat(outcomes(run, "DUPLICATE")).containsExactlyInAnyOrderElementsOf(minus(duplicated, lost));
        long mangledLinesInPeriod = bank.rows().stream()
                .filter(r -> r.bankRef().startsWith("HDFCREF") && r.txnDate().equals(day)).count();
        assertThat(outcomes(run, "UNMATCHED_BANK")).hasSize((int) mangledLinesInPeriod)
                .allMatch(k -> k.startsWith("?:"));
        System.out.printf("M7 baseline, exact only: %d txns, %d matched (%.2f%%), %d missing, %d mangled, %d shifted%n",
                txns.size(), outcomes(run, "MATCHED").size(), 100.0 * outcomes(run, "MATCHED").size() / txns.size(),
                missing.size(), mangled.size(), shifted.size());
    }

    // ---- helpers ----

    /**
     * One business day of ledger activity, stored the way the ledger.entries consumer stores it. Mostly sales;
     * some single partial refunds, some payments refunded twice with the SAME amount (legit, not a duplicate),
     * a few chargebacks.
     */
    List<LedgerTxn> ledgerDay(LocalDate day, int payments, Random random) {
        List<LedgerTxn> txns = new ArrayList<>();
        for (int i = 0; i < payments; i++) {
            String pay = "pay_" + UUID.randomUUID();
            long amount = 100 + random.nextLong(1_000_000);
            txns.add(new LedgerTxn(Kind.CAPTURE, pay, amount, day));
            double roll = random.nextDouble();
            if (roll < 0.10) {
                txns.add(new LedgerTxn(Kind.REFUND, pay, amount / 3 + 1, day));
            } else if (roll < 0.13) {
                txns.add(new LedgerTxn(Kind.REFUND, pay, amount / 4 + 1, day));
                txns.add(new LedgerTxn(Kind.REFUND, pay, amount / 4 + 1, day));
            } else if (roll < 0.14) {
                txns.add(new LedgerTxn(Kind.CHARGEBACK, pay, amount, day));
            }
        }
        for (LedgerTxn t : txns) {
            jdbc.sql("""
                            INSERT INTO ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date)
                            VALUES (:id, :ev, :p, :k, :a, 'INR', :d)""")
                    .param("id", ENTRY_IDS.getAndIncrement()).param("ev", UUID.randomUUID()).param("p", t.paymentId())
                    .param("k", t.kind().name()).param("a", t.amount()).param("d", t.txnDate()).update();
        }
        return txns;
    }

    void importFile(String name, List<BankRow> rows) throws Exception {
        Path file = dir.resolve(name);
        Files.writeString(file, BankCsv.write(rows));
        var result = importer.importFile(file);
        assertThat(result.status()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(result.rejected()).isZero();
    }

    /** "paymentId:type" per result of that outcome: a list, because the same key can legitimately repeat. */
    List<String> outcomes(long run, String outcome) {
        return jdbc.sql("SELECT COALESCE(payment_id, '?') || ':' || type FROM match_results WHERE run_id = :r AND outcome = :o")
                .param("r", run).param("o", outcome).query(String.class).list();
    }

    static List<String> keys(List<InjectedIssue> issues, String kind) {
        return issues.stream().filter(i -> i.kind().equals(kind)).map(i -> i.paymentId() + ":" + i.type()).toList();
    }

    static List<String> plus(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    /** each key once per txn: in a, or in b, or in both */
    static List<String> union(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(minus(b, a));
        return all;
    }

    /** a without b, counting repeats (a row both delayed AND duplicated isn't in the T+1 file at all). */
    static List<String> minus(List<String> a, List<String> b) {
        List<String> left = new ArrayList<>(a);
        b.forEach(left::remove);
        return left;
    }

    static LocalDate monday(int year, int month) {
        LocalDate d = LocalDate.of(year, month, 1);
        while (d.getDayOfWeek() != DayOfWeek.MONDAY) d = d.plusDays(1);
        return d;
    }
}
