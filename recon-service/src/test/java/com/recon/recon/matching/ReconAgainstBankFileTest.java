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
    static final String AGGREGATED_MERCHANT = "m_agg";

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
     * M7: realistic mess (mangled references and shifted dates too), measured per rule. Exact + the ±1 day window
     * handle shifted dates; Rule 2 handles mangled references unless that would be a guess.
     */
    @Test
    void fuzzyMessIsPlacedAndMeasuredPerRule() throws Exception {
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

        // a mangled row the bank ALSO sent twice: two reference-less lines want one txn → ambiguous, left for a human
        List<String> ambiguous = mangled.stream().filter(duplicated::contains).toList();
        assertThat(outcomes(run, "UNMATCHED_INTERNAL")).containsExactlyInAnyOrderElementsOf(plus(missing, ambiguous));
        assertThat(outcomes(run, "DUPLICATE")).as("a shifted row's copy belongs to the next day's run")
                .containsExactlyInAnyOrderElementsOf(minus(duplicated, union(mangled, shifted)));
        // the truth file says which payment each HDFCREF… line really was
        var truePayment = new java.util.HashMap<String, String>();
        bank.issues().stream().filter(i -> i.kind().equals("MANGLED_REF"))
                .forEach(i -> truePayment.put(i.detail().substring("bank wrote ".length()), i.paymentId()));
        long ambiguousLinesInPeriod = bank.rows().stream()
                .filter(r -> r.bankRef().startsWith("HDFCREF") && r.txnDate().equals(day))
                .filter(r -> ambiguous.contains(truePayment.get(r.bankRef()) + ":" + r.type()))
                .count();
        assertThat(outcomes(run, "UNMATCHED_BANK")).hasSize((int) ambiguousLinesInPeriod).allMatch(k -> k.startsWith("?:"));

        // every fuzzy match is RIGHT
        var fuzzy = jdbc.sql("""
                        SELECT l.bank_ref, r.payment_id FROM match_results r JOIN settlement_lines l ON l.id = r.settlement_line_id
                        WHERE r.run_id = :r AND r.rule = 'AMOUNT_DATE'""")
                .param("r", run).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).list();
        assertThat(fuzzy).hasSize(mangled.size() - ambiguous.size());
        fuzzy.forEach(f -> assertThat(f[1]).as(f[0]).isEqualTo(truePayment.get(f[0])));

        var perRule = jdbc.sql("SELECT rule, count(*) FROM match_results WHERE run_id = :r AND outcome = 'MATCHED' GROUP BY rule ORDER BY rule")
                .param("r", run).query((rs, n) -> rs.getString(1) + "=" + rs.getLong(2)).list();
        System.out.printf("M7 measured: %d txns, matched %s (%.2f%%); truth: %d missing, %d mangled, %d shifted, %d duplicated%n",
                txns.size(), perRule, 100.0 * outcomes(run, "MATCHED").size() / txns.size(),
                missing.size(), mangled.size(), shifted.size(), duplicated.size());
    }

    /**
     * M7 done-when: every kind of mess, including one merchant the bank pays in aggregated lines, measured per
     * rule. Rule 3 can explain a payout line when nothing, or exactly one payment, is missing from it.
     */
    @Test
    void everyRuleIsMeasuredOnTheFullMess() throws Exception {
        LocalDate day = monday(2031, 11);
        List<LedgerTxn> txns = ledgerDay(day, 3_000, new Random(4));
        var bank = BankFileGenerator.generate(txns, MessConfig.realistic(11).aggregating(AGGREGATED_MERCHANT));
        List<String> missing = keys(bank.issues(), "MISSING");
        List<String> ambiguousMangled = keys(bank.issues(), "MANGLED_REF").stream()
                .filter(keys(bank.issues(), "DUPLICATE")::contains).toList();
        importFile("hdfc-all.csv", bank.rows());

        long run = runs.run(day, day);

        // what rule 3 should do with each of the aggregated merchant's groups (type + date)
        long expectPayoutMatches = 0, unpaidInGroupsBeyondTheBound = 0, payoutLinesBeyondTheBound = 0;
        var groups = txns.stream().filter(t -> AGGREGATED_MERCHANT.equals(t.merchantId()))
                .collect(java.util.stream.Collectors.groupingBy(t -> t.kind().bankType));
        for (List<LedgerTxn> group : groups.values()) {
            List<LedgerTxn> unpaid = group.stream().filter(t -> missing.contains(t.paymentId() + ":" + t.kind().bankType)).toList();
            if (unpaid.size() == group.size()) {
                continue;                                               // no line at all
            }
            boolean oneUnambiguous = unpaid.size() == 1
                    && group.stream().filter(t -> t.amount() == unpaid.get(0).amount()).count() == 1;
            if (unpaid.isEmpty() || oneUnambiguous) {
                expectPayoutMatches += group.size() - unpaid.size();
            } else {
                unpaidInGroupsBeyondTheBound += group.size() - unpaid.size();
                payoutLinesBeyondTheBound++;
            }
        }
        var perRule = new java.util.TreeMap<String, Long>();
        jdbc.sql("SELECT rule, count(*) FROM match_results WHERE run_id = :r AND outcome = 'MATCHED' GROUP BY rule")
                .param("r", run).query((rs, n) -> perRule.put(rs.getString(1), rs.getLong(2))).list();

        assertThat(perRule.getOrDefault("PAYOUT", 0L)).isEqualTo(expectPayoutMatches);
        assertThat(expectPayoutMatches).as("the mess should give rule 3 something to do").isPositive();
        assertThat(outcomes(run, "UNMATCHED_INTERNAL"))
                .hasSize(missing.size() + ambiguousMangled.size() + (int) unpaidInGroupsBeyondTheBound);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM match_results r
                        JOIN ledger_txns t ON t.entry_id = r.entry_id JOIN settlement_lines l ON l.id = r.settlement_line_id
                        WHERE r.run_id = :r AND r.rule = 'PAYOUT'
                          AND (t.merchant_id <> l.merchant_id OR t.txn_date <> l.txn_date)""")
                .param("r", run).query(Long.class).single()).as("a payout only pays its own merchant's day").isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM match_results WHERE run_id = :r AND outcome = 'UNMATCHED_BANK' AND rule IS NULL")
                .param("r", run).query(Long.class).single()).isGreaterThanOrEqualTo(payoutLinesBeyondTheBound);

        long matched = perRule.values().stream().mapToLong(Long::longValue).sum();
        System.out.printf("M7 per rule: %d txns → %s = %d matched (%.2f%%); unmatched %d (truth: %d missing)%n",
                txns.size(), perRule, matched, 100.0 * matched / txns.size(), outcomes(run, "UNMATCHED_INTERNAL").size(), missing.size());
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
            String merchant = i % 25 == 0 ? AGGREGATED_MERCHANT : "m_item";     // 4% of payments
            long amount = 100 + random.nextLong(1_000_000);
            txns.add(new LedgerTxn(Kind.CAPTURE, pay, amount, day, merchant));
            double roll = random.nextDouble();
            if (roll < 0.10) {
                txns.add(new LedgerTxn(Kind.REFUND, pay, amount / 3 + 1, day, merchant));
            } else if (roll < 0.13) {
                txns.add(new LedgerTxn(Kind.REFUND, pay, amount / 4 + 1, day, merchant));
                txns.add(new LedgerTxn(Kind.REFUND, pay, amount / 4 + 1, day, merchant));
            } else if (roll < 0.14) {
                txns.add(new LedgerTxn(Kind.CHARGEBACK, pay, amount, day, merchant));
            }
        }
        for (LedgerTxn t : txns) {
            jdbc.sql("""
                            INSERT INTO ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date, merchant_id)
                            VALUES (:id, :ev, :p, :k, :a, 'INR', :d, :m)""")
                    .param("id", ENTRY_IDS.getAndIncrement()).param("ev", UUID.randomUUID()).param("p", t.paymentId())
                    .param("k", t.kind().name()).param("a", t.amount()).param("d", t.txnDate())
                    .param("m", t.merchantId()).update();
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
