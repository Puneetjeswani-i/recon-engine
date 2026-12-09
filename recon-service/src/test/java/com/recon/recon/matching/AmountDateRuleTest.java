package com.recon.recon.matching;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Plain unit tests for Rule 2. "No ref" = a bank line whose paymentId is null (the bank wrote HDFCREF…). */
class AmountDateRuleTest {

    static final LocalDate DAY = LocalDate.of(2026, 12, 8);
    static final AtomicLong IDS = new AtomicLong(1);

    final AmountDateRule rule = new AmountDateRule();

    static InternalTxn ours(String payment, String type, long amount, LocalDate day) {
        return new InternalTxn(IDS.getAndIncrement(), payment, type, amount, day);
    }

    static BankLine noRef(String type, long gross, LocalDate day) {
        return new BankLine(IDS.getAndIncrement(), null, type, gross, day);
    }

    // ---- the two helpers ----

    @Test
    void windowIsOneDayEitherWay() {
        var t = ours("pay_1", "SALE", 500, DAY);
        assertThat(AmountDateRule.withinWindow(t, noRef("SALE", 500, DAY))).isTrue();
        assertThat(AmountDateRule.withinWindow(t, noRef("SALE", 500, DAY.plusDays(1)))).isTrue();
        assertThat(AmountDateRule.withinWindow(t, noRef("SALE", 500, DAY.minusDays(1)))).isTrue();
        assertThat(AmountDateRule.withinWindow(t, noRef("SALE", 500, DAY.plusDays(2)))).isFalse();
        assertThat(AmountDateRule.withinWindow(t, noRef("SALE", 500, DAY.minusDays(2)))).isFalse();
    }

    @Test
    void sameDayIsMoreCertainThanADayApart() {
        var t = ours("pay_1", "SALE", 500, DAY);
        assertThat(AmountDateRule.confidence(t, noRef("SALE", 500, DAY))).isEqualTo(AmountDateRule.SAME_DAY);
        assertThat(AmountDateRule.confidence(t, noRef("SALE", 500, DAY.plusDays(1)))).isEqualTo(AmountDateRule.NEXT_DAY);
        assertThat(AmountDateRule.confidence(t, noRef("SALE", 500, DAY.minusDays(1)))).isEqualTo(AmountDateRule.NEXT_DAY);
    }

    // ---- the rule ----

    @Test
    void theOnlyCandidateOnTheSameDayMatches() {
        var t = ours("pay_2", "SALE", 12_345, DAY);
        var b = noRef("SALE", 12_345, DAY);

        RuleResult r = rule.apply(List.of(t), List.of(b));

        assertThat(r.matches()).containsExactly(new RuleResult.Match(t, b, AmountDateRule.SAME_DAY));
        assertThat(r.leftoverInternal()).isEmpty();
        assertThat(r.leftoverBank()).isEmpty();
    }

    @Test
    void aDayOffStillMatchesButLessSurely() {
        var t = ours("pay_3", "REFUND", 700, DAY);
        var b = noRef("REFUND", 700, DAY.plusDays(1));

        RuleResult r = rule.apply(List.of(t), List.of(b));

        assertThat(r.matches()).containsExactly(new RuleResult.Match(t, b, AmountDateRule.NEXT_DAY));
    }

    @Test
    void twoDaysOffIsOutsideTheWindow() {
        var t = ours("pay_4", "SALE", 700, DAY);
        var b = noRef("SALE", 700, DAY.plusDays(2));

        RuleResult r = rule.apply(List.of(t), List.of(b));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverInternal()).containsExactly(t);
        assertThat(r.leftoverBank()).containsExactly(b);
    }

    @Test
    void typeAndAmountMustBeEqual() {
        var sale = ours("pay_5", "SALE", 700, DAY);
        var refund = ours("pay_6", "REFUND", 701, DAY);

        RuleResult r = rule.apply(List.of(sale, refund), List.of(noRef("REFUND", 700, DAY), noRef("SALE", 701, DAY)));

        assertThat(r.matches()).isEmpty();
    }

    @Test
    void twoPossibleTxnsForOneLineIsAmbiguous() {
        var a = ours("pay_7a", "SALE", 500, DAY);
        var b = ours("pay_7b", "SALE", 500, DAY.plusDays(1));     // even though a is "closer"
        var line = noRef("SALE", 500, DAY);

        RuleResult r = rule.apply(List.of(a, b), List.of(line));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverInternal()).containsExactlyInAnyOrder(a, b);
        assertThat(r.leftoverBank()).containsExactly(line);
    }

    @Test
    void twoLinesWantingTheSameTxnIsAmbiguousToo() {
        var t = ours("pay_8", "SALE", 500, DAY);
        var first = noRef("SALE", 500, DAY);
        var second = noRef("SALE", 500, DAY.plusDays(1));

        RuleResult r = rule.apply(List.of(t), List.of(first, second));

        assertThat(r.matches()).isEmpty();                        // not "first come, first served"
        assertThat(r.leftoverInternal()).containsExactly(t);
        assertThat(r.leftoverBank()).containsExactlyInAnyOrder(first, second);
    }

    @Test
    void aLineWithOurReferenceIsNotThisRulesBusiness() {
        var t = ours("pay_9", "SALE", 500, DAY);
        var refLine = new BankLine(IDS.getAndIncrement(), "pay_other", "SALE", 500, DAY);

        RuleResult r = rule.apply(List.of(t), List.of(refLine));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverBank()).containsExactly(refLine);
    }

    @Test
    void anAggregatedPayoutLineIsNotThisRulesBusiness() {
        var t = ours("pay_9b", "SALE", 500, DAY);
        var payout = new BankLine(IDS.getAndIncrement(), null, "SALE", 500, DAY, "m_one_sale_today");

        RuleResult r = rule.apply(List.of(t), List.of(payout));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverBank()).containsExactly(payout);
    }

    @Test
    void severalUnambiguousPairsAllMatch() {
        var t1 = ours("pay_10", "SALE", 100, DAY);
        var t2 = ours("pay_11", "SALE", 200, DAY);
        var t3 = ours("pay_12", "CHARGEBACK", 100, DAY);
        var b1 = noRef("SALE", 100, DAY);
        var b2 = noRef("SALE", 200, DAY.minusDays(1));
        var b3 = noRef("CHARGEBACK", 100, DAY);

        RuleResult r = rule.apply(List.of(t1, t2, t3), List.of(b3, b2, b1));

        assertThat(r.matches()).containsExactlyInAnyOrder(
                new RuleResult.Match(t1, b1, AmountDateRule.SAME_DAY),
                new RuleResult.Match(t2, b2, AmountDateRule.NEXT_DAY),
                new RuleResult.Match(t3, b3, AmountDateRule.SAME_DAY));
    }

    @Test
    void neverDuplicatesAndEveryInputComesOutExactlyOnce() {
        List<InternalTxn> internal = new ArrayList<>();
        List<BankLine> bank = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            String type = i % 4 == 0 ? "REFUND" : "SALE";
            long amount = i % 2 == 0 ? 1_000_000L + i : 100L * (i % 10 + 1);   // half unique, half colliding
            LocalDate d = DAY.plusDays(i % 3);
            if (i % 5 != 0) internal.add(ours("pay_m" + i, type, amount, d));
            if (i % 3 != 0) bank.add(noRef(type, amount, d.plusDays(i % 2)));
            if (i % 7 == 0) bank.add(new BankLine(IDS.getAndIncrement(), "pay_m" + i, type, amount, d));
        }

        RuleResult r = rule.apply(internal, bank);

        assertThat(r.duplicates()).isEmpty();
        List<InternalTxn> internalOut = new ArrayList<>(r.leftoverInternal());
        r.matches().forEach(m -> internalOut.add(m.internal()));
        List<BankLine> bankOut = new ArrayList<>(r.leftoverBank());
        r.matches().forEach(m -> bankOut.add(m.bank()));
        assertThat(internalOut).containsExactlyInAnyOrderElementsOf(internal);
        assertThat(bankOut).containsExactlyInAnyOrderElementsOf(bank);
        r.matches().forEach(m -> {
            assertThat(m.bank().paymentId()).isNull();
            assertThat(AmountDateRule.Key.of(m.internal())).isEqualTo(AmountDateRule.Key.of(m.bank()));
            assertThat(AmountDateRule.withinWindow(m.internal(), m.bank())).isTrue();
        });
        assertThat(r.matches()).as("some pairs are unambiguous").isNotEmpty();
    }
}
