package com.recon.recon.matching;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Plain unit tests: no Spring, no database. These are the rules your ExactMatchRule has to follow. */
class ExactMatchRuleTest {

    static final LocalDate DAY = LocalDate.of(2026, 12, 8);
    static final AtomicLong IDS = new AtomicLong(1);

    final ExactMatchRule rule = new ExactMatchRule();

    static InternalTxn ours(String payment, String type, long amount) {
        return new InternalTxn(IDS.getAndIncrement(), payment, type, amount, DAY);
    }

    static BankLine theirs(String payment, String type, long gross) {
        return new BankLine(IDS.getAndIncrement(), payment, type, gross, DAY);
    }

    @Test
    void sameSaleOnBothSidesMatches() {
        var t = ours("pay_1", "SALE", 100_000);
        var b = theirs("pay_1", "SALE", 100_000);

        RuleResult r = rule.apply(List.of(t), List.of(b));

        assertThat(r.matches()).containsExactly(new RuleResult.Match(t, b));
        assertThat(r.duplicates()).isEmpty();
        assertThat(r.leftoverInternal()).isEmpty();
        assertThat(r.leftoverBank()).isEmpty();
    }

    @Test
    void twoPartialRefundsWithDifferentAmountsPairByAmount() {
        var r200 = ours("pay_2", "REFUND", 20_000);
        var r300 = ours("pay_2", "REFUND", 30_000);
        var b300 = theirs("pay_2", "REFUND", 30_000);    // bank lists them in the other order
        var b200 = theirs("pay_2", "REFUND", 20_000);

        RuleResult r = rule.apply(List.of(r200, r300), List.of(b300, b200));

        assertThat(r.matches()).containsExactlyInAnyOrder(new RuleResult.Match(r300, b300), new RuleResult.Match(r200, b200));
        assertThat(r.duplicates()).isEmpty();
    }

    @Test
    void twoRefundsOfTheSameAmountAreTwoMatchesNotADuplicate() {
        var first = ours("pay_3", "REFUND", 30_000);
        var second = ours("pay_3", "REFUND", 30_000);
        var b1 = theirs("pay_3", "REFUND", 30_000);
        var b2 = theirs("pay_3", "REFUND", 30_000);

        RuleResult r = rule.apply(List.of(first, second), List.of(b1, b2));

        assertThat(r.matches()).hasSize(2);
        assertThat(r.duplicates()).isEmpty();
        assertThat(r.leftoverInternal()).isEmpty();
        assertThat(r.leftoverBank()).isEmpty();
    }

    @Test
    void bankReportingOneRefundTwiceIsADuplicate() {
        // the pay_77 case: we refunded ₹300 once, the bank lists it twice
        var t = ours("pay_77", "REFUND", 30_000);
        var first = theirs("pay_77", "REFUND", 30_000);
        var again = theirs("pay_77", "REFUND", 30_000);

        RuleResult r = rule.apply(List.of(t), List.of(first, again));

        assertThat(r.matches()).containsExactly(new RuleResult.Match(t, first));   // the FIRST copy matches
        assertThat(r.duplicates()).containsExactly(again);
        assertThat(r.leftoverBank()).isEmpty();
    }

    @Test
    void bankLineWeKnowNothingAboutIsLeftOver() {
        var b = theirs("pay_4", "SALE", 5_000);

        RuleResult r = rule.apply(List.of(), List.of(b));

        assertThat(r.leftoverBank()).containsExactly(b);
        assertThat(r.duplicates()).isEmpty();          // not a duplicate: nothing was matched before
        assertThat(r.matches()).isEmpty();
    }

    @Test
    void txnTheBankDidNotReportIsLeftOver() {
        var t = ours("pay_5", "SALE", 5_000);

        RuleResult r = rule.apply(List.of(t), List.of());

        assertThat(r.leftoverInternal()).containsExactly(t);
    }

    @Test
    void oneBankLineForTwoOfOurTxnsLeavesOneOfOursOver() {
        var a = ours("pay_6", "REFUND", 30_000);
        var b = ours("pay_6", "REFUND", 30_000);
        var line = theirs("pay_6", "REFUND", 30_000);

        RuleResult r = rule.apply(List.of(a, b), List.of(line));

        assertThat(r.matches()).hasSize(1);
        assertThat(r.leftoverInternal()).hasSize(1);
        assertThat(r.duplicates()).isEmpty();
    }

    @Test
    void saleAndRefundOfTheSameAmountDoNotCrossMatch() {
        var sale = ours("pay_7", "SALE", 30_000);
        var refundLine = theirs("pay_7", "REFUND", 30_000);

        RuleResult r = rule.apply(List.of(sale), List.of(refundLine));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverInternal()).containsExactly(sale);
        assertThat(r.leftoverBank()).containsExactly(refundLine);
    }

    @Test
    void onePaisaOffIsNotExact() {
        var t = ours("pay_8", "SALE", 100_000);
        var b = theirs("pay_8", "SALE", 99_999);

        RuleResult r = rule.apply(List.of(t), List.of(b));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverInternal()).containsExactly(t);
        assertThat(r.leftoverBank()).containsExactly(b);
    }

    @Test
    void differentPaymentsDoNotMatch() {
        var t = ours("pay_9a", "SALE", 1_000);
        var b = theirs("pay_9b", "SALE", 1_000);

        RuleResult r = rule.apply(List.of(t), List.of(b));

        assertThat(r.matches()).isEmpty();
    }

    @Test
    void everyInputComesOutExactlyOnce() {
        List<InternalTxn> internal = new ArrayList<>();
        List<BankLine> bank = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            String pay = "pay_m" + (i % 37);
            String type = i % 3 == 0 ? "REFUND" : "SALE";
            long amount = 1_000L * (i % 5 + 1);
            if (i % 4 != 0) internal.add(ours(pay, type, amount));
            if (i % 6 != 0) bank.add(theirs(pay, type, amount));
            if (i % 11 == 0) bank.add(theirs(pay, type, amount));        // a repeat
        }

        RuleResult r = rule.apply(internal, bank);

        List<InternalTxn> internalOut = new ArrayList<>(r.leftoverInternal());
        r.matches().forEach(m -> internalOut.add(m.internal()));
        List<BankLine> bankOut = new ArrayList<>(r.leftoverBank());
        bankOut.addAll(r.duplicates());
        r.matches().forEach(m -> bankOut.add(m.bank()));
        assertThat(internalOut).containsExactlyInAnyOrderElementsOf(internal);
        assertThat(bankOut).containsExactlyInAnyOrderElementsOf(bank);
        r.matches().forEach(m -> assertThat(ExactMatchRule.Key.of(m.internal())).isEqualTo(ExactMatchRule.Key.of(m.bank())));
    }
}
