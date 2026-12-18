package com.recon.recon.classify;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.banksim.BankCsv;
import com.recon.banksim.BankFileGenerator;
import com.recon.banksim.InjectedIssue;
import com.recon.banksim.InjectedIssue.Category;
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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
 * One day of transactions with every kind of break bank-sim can make, through the real import and recon run.
 * For each break, its TRUE cause comes from bank-sim's truth file, and the evidence must show the facts that
 * cause leaves behind.
 */
@SpringBootTest
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EvidenceTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final LocalDate DAY = LocalDate.of(2031, 5, 6);
    static final Pattern POSTED = Pattern.compile("posted (\\d\\d:\\d\\d)");

    @Autowired
    SettlementImporter importer;

    @Autowired
    ReconRunService runs;

    @Autowired
    EvidenceBuilder builder;

    @Autowired
    JdbcClient jdbc;

    /** break id → its true category (only breaks with exactly one cause) */
    final Map<Long, Category> truth = new HashMap<>();

    @BeforeAll
    void oneMessyDay(@TempDir Path dir) throws Exception {
        Random random = new Random(7);
        List<LedgerTxn> txns = new ArrayList<>();
        for (int i = 0; i < 3_000; i++) {
            String pay = "pay_" + UUID.randomUUID();
            long amount = 10_000 + random.nextLong(2_000_000);
            txns.add(new LedgerTxn(Kind.CAPTURE, pay, amount, DAY));
            if (random.nextDouble() < 0.2) {
                txns.add(new LedgerTxn(Kind.REFUND, pay, amount / 2 + 1, DAY));
            }
        }
        var bank = BankFileGenerator.generate(txns, MessConfig.forClassifier(7));

        Map<String, LocalTime> postedAt = new HashMap<>();
        for (InjectedIssue issue : bank.issues()) {
            Matcher m = POSTED.matcher(issue.detail());
            if (m.find()) {
                postedAt.put(issue.paymentId() + ":" + issue.type(), LocalTime.parse(m.group(1)));
            }
        }
        long entryId = 1;
        for (LedgerTxn t : txns) {
            String key = t.paymentId() + ":" + t.kind().bankType;
            LocalTime time = postedAt.getOrDefault(key, LocalTime.of(9, 0).plusMinutes(random.nextInt(13 * 60)));
            jdbc.sql("""
                            INSERT INTO ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date, received_at)
                            VALUES (:id, :ev, :p, :k, :a, 'INR', :d, :at)""")
                    .param("id", entryId++).param("ev", UUID.randomUUID()).param("p", t.paymentId())
                    .param("k", t.kind().name()).param("a", t.amount()).param("d", t.txnDate())
                    .param("at", ZonedDateTime.of(DAY, time, EvidenceBuilder.INDIA).toOffsetDateTime()).update();
        }
        Path file = dir.resolve("classifier.csv");
        Files.writeString(file, BankCsv.write(bank.rows()));
        assertThat(importer.importFile(file).status()).isEqualTo(BatchStatus.COMPLETED);
        runs.run(DAY, DAY);

        Map<String, List<Category>> causes = new HashMap<>();
        bank.issues().forEach(i -> i.category().ifPresent(c ->
                causes.computeIfAbsent(i.paymentId() + ":" + i.type(), k -> new ArrayList<>()).add(c)));
        jdbc.sql("SELECT id, payment_id || ':' || type FROM breaks WHERE payment_id IS NOT NULL")
                .query((rs, n) -> {
                    List<Category> c = causes.get(rs.getString(2));
                    if (c != null && c.size() == 1) {
                        truth.put(rs.getLong(1), c.getFirst());
                    }
                    return null;
                }).list();
    }

    List<Evidence> evidenceFor(Category category) {
        return truth.entrySet().stream().filter(e -> e.getValue() == category)
                .map(e -> builder.forBreak(e.getKey())).toList();
    }

    @Test
    void everyCategoryShowsUpAsBreaks() {
        assertThat(truth.values()).contains(Category.values());
    }

    @Test
    void anMdrDeductionShowsBothSidesAndAGapOfExactlyTheFee() {
        List<Evidence> mdr = evidenceFor(Category.MDR_DEDUCTION);
        assertThat(mdr).isNotEmpty().allSatisfy(e -> {
            assertThat(e.otherSideAmount()).isNotNull();
            assertThat(e.gapIsExpectedFee()).isTrue();
        });
        assertThat(mdr).extracting(Evidence::kind).contains("UNMATCHED_INTERNAL", "UNMATCHED_BANK");
    }

    @Test
    void noOtherCauseLooksLikeAFeeGap() {
        for (Category other : List.of(Category.REFUND_PENDING, Category.DUPLICATE, Category.TIMING, Category.UNKNOWN)) {
            assertThat(evidenceFor(other)).as(other.name()).noneMatch(Evidence::gapIsExpectedFee);
        }
    }

    @Test
    void aTimingBreakWasPostedAfterTheCutoffAndTomorrowsFileIsNotInYet() {
        assertThat(evidenceFor(Category.TIMING)).isNotEmpty().allSatisfy(e -> {
            assertThat(e.afterBankCutoff()).isTrue();
            assertThat(e.nextDayBankFileIn()).isFalse();
            assertThat(e.otherSideAmount()).isNull();
        });
        assertThat(evidenceFor(Category.UNKNOWN)).noneMatch(Evidence::afterBankCutoff);
    }

    @Test
    void aPendingRefundIsARefundWithNothingAtTheBank() {
        assertThat(evidenceFor(Category.REFUND_PENDING)).isNotEmpty().allSatisfy(e -> {
            assertThat(e.type()).isEqualTo("REFUND");
            assertThat(e.kind()).isEqualTo("UNMATCHED_INTERNAL");
            assertThat(e.otherSideAmount()).isNull();
        });
    }

    @Test
    void theDescriptionStatesTheFactsInPlainWords() {
        Evidence mdr = evidenceFor(Category.MDR_DEDUCTION).stream()
                .filter(e -> e.kind().equals("UNMATCHED_INTERNAL")).findFirst().orElseThrow();
        assertThat(mdr.describe())
                .contains("In our books but not matched")
                .contains("The same payment IS on the bank's statement")
                .contains("exactly the fee plus GST")
                .contains("before the bank's daily cut-off");
    }
}
