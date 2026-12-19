package com.recon.recon.classify;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.banksim.InjectedIssue.Category;
import com.recon.recon.matching.ReconRunService;
import com.recon.recon.settlement.SettlementImporter;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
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
        truth.putAll(BrokenDay.load(DAY, 3_000, 7, jdbc, importer, runs, dir));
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
