package com.recon.recon.classify;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.banksim.BankCsv;
import com.recon.banksim.BankFileGenerator;
import com.recon.banksim.InjectedIssue;
import com.recon.banksim.LedgerTxn;
import com.recon.banksim.LedgerTxn.Kind;
import com.recon.banksim.MessConfig;
import com.recon.recon.matching.ReconRunService;
import com.recon.recon.settlement.SettlementImporter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.batch.core.BatchStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * One day of payments with every kind of break bank-sim can make, put through the real import and recon run.
 * Returns each break's TRUE cause from bank-sim's truth file: the answer key for classifier tests and the eval.
 */
final class BrokenDay {

    private static final Pattern POSTED = Pattern.compile("posted (\\d\\d:\\d\\d)");
    private static final AtomicEntryIds ENTRY_IDS = new AtomicEntryIds();

    private BrokenDay() {
    }

    /** break id → its true category, for breaks with exactly one cause */
    static Map<Long, InjectedIssue.Category> load(LocalDate day, int payments, long seed, JdbcClient jdbc,
                                                 SettlementImporter importer, ReconRunService runs, Path dir) throws Exception {
        Random random = new Random(seed);
        List<LedgerTxn> txns = new ArrayList<>();
        for (int i = 0; i < payments; i++) {
            String pay = "pay_" + UUID.randomUUID();
            long amount = 10_000 + random.nextLong(2_000_000);
            txns.add(new LedgerTxn(Kind.CAPTURE, pay, amount, day));
            if (random.nextDouble() < 0.2) {
                txns.add(new LedgerTxn(Kind.REFUND, pay, amount / 2 + 1, day));
            }
        }
        var bank = BankFileGenerator.generate(txns, MessConfig.forClassifier(seed));

        Map<String, LocalTime> postedAt = new HashMap<>();
        for (InjectedIssue issue : bank.issues()) {
            Matcher m = POSTED.matcher(issue.detail());
            if (m.find()) {
                postedAt.put(issue.paymentId() + ":" + issue.type(), LocalTime.parse(m.group(1)));
            }
        }
        for (LedgerTxn t : txns) {
            LocalTime time = postedAt.getOrDefault(t.paymentId() + ":" + t.kind().bankType,
                    LocalTime.of(9, 0).plusMinutes(random.nextInt(13 * 60)));      // 09:00-21:59, before cut-off
            jdbc.sql("""
                            INSERT INTO ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date, received_at)
                            VALUES (:id, :ev, :p, :k, :a, 'INR', :d, :at)""")
                    .param("id", ENTRY_IDS.next()).param("ev", UUID.randomUUID()).param("p", t.paymentId())
                    .param("k", t.kind().name()).param("a", t.amount()).param("d", t.txnDate())
                    .param("at", ZonedDateTime.of(day, time, EvidenceBuilder.INDIA).toOffsetDateTime()).update();
        }
        Path file = dir.resolve("broken-" + day + ".csv");
        Files.writeString(file, BankCsv.write(bank.rows()));
        assertThat(importer.importFile(file).status()).isEqualTo(BatchStatus.COMPLETED);
        runs.run(day, day);

        Map<String, List<InjectedIssue.Category>> causes = new HashMap<>();
        bank.issues().forEach(i -> i.category().ifPresent(c ->
                causes.computeIfAbsent(i.paymentId() + ":" + i.type(), k -> new ArrayList<>()).add(c)));
        Map<Long, InjectedIssue.Category> truth = new HashMap<>();
        jdbc.sql("SELECT id, payment_id || ':' || type FROM breaks WHERE payment_id IS NOT NULL AND txn_date = :d")
                .param("d", day)
                .query((rs, n) -> {
                    List<InjectedIssue.Category> c = causes.get(rs.getString(2));
                    if (c != null && c.size() == 1) {
                        truth.put(rs.getLong(1), c.getFirst());
                    }
                    return null;
                }).list();
        return truth;
    }

    /** Entry ids unique across days loaded in one JVM. */
    private static final class AtomicEntryIds {
        private final java.util.concurrent.atomic.AtomicLong next = new java.util.concurrent.atomic.AtomicLong(1_000_000);

        long next() {
            return next.getAndIncrement();
        }
    }
}
