package com.recon.recon.matching;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Plain unit tests for rule 3: one aggregated payout line ↔ many of our txns. */
class PayoutRuleTest {

    static final LocalDate DAY = LocalDate.of(2026, 12, 8);
    static final AtomicLong IDS = new AtomicLong(1);

    final PayoutRule rule = new PayoutRule();

    static InternalTxn ours(String merchant, String type, long amount, LocalDate day) {
        return new InternalTxn(IDS.getAndIncrement(), "pay_" + IDS.get(), type, amount, day, merchant);
    }

    static BankLine payout(String merchant, String type, long gross, LocalDate day) {
        return new BankLine(IDS.getAndIncrement(), null, type, gross, day, merchant);
    }

    static List<InternalTxn> matchedInternal(RuleResult r) {
        return r.matches().stream().map(RuleResult.Match::internal).toList();
    }

    @Test
    void theWholeGroupAddsUp() {
        var a = ours("m_x", "SALE", 1_000, DAY);
        var b = ours("m_x", "SALE", 2_500, DAY);
        var c = ours("m_x", "SALE", 500, DAY);
        var line = payout("m_x", "SALE", 4_000, DAY);

        RuleResult r = rule.apply(List.of(a, b, c), List.of(line));

        assertThat(r.matches()).containsExactlyInAnyOrder(
                new RuleResult.Match(a, line, PayoutRule.WHOLE_GROUP),
                new RuleResult.Match(b, line, PayoutRule.WHOLE_GROUP),
                new RuleResult.Match(c, line, PayoutRule.WHOLE_GROUP));
        assertThat(r.leftoverInternal()).isEmpty();
        assertThat(r.leftoverBank()).isEmpty();
    }

    @Test
    void oneTxnTheBankDidNotPayIsLeftOut() {
        var a = ours("m_x", "SALE", 1_000, DAY);
        var unpaid = ours("m_x", "SALE", 2_500, DAY);
        var c = ours("m_x", "SALE", 500, DAY);
        var line = payout("m_x", "SALE", 1_500, DAY);          // 4,000 − 2,500

        RuleResult r = rule.apply(List.of(a, unpaid, c), List.of(line));

        assertThat(r.matches()).containsExactlyInAnyOrder(
                new RuleResult.Match(a, line, PayoutRule.ALL_BUT_ONE),
                new RuleResult.Match(c, line, PayoutRule.ALL_BUT_ONE));
        assertThat(r.leftoverInternal()).containsExactly(unpaid);
        assertThat(r.leftoverBank()).isEmpty();
    }

    @Test
    void twoTxnsCouldBeTheUnpaidOneSoItsAHumansCall() {
        var a = ours("m_x", "SALE", 700, DAY);
        var b = ours("m_x", "SALE", 700, DAY);
        var c = ours("m_x", "SALE", 300, DAY);
        var line = payout("m_x", "SALE", 1_000, DAY);          // a or b is missing: which payment wasn't paid?

        RuleResult r = rule.apply(List.of(a, b, c), List.of(line));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverInternal()).containsExactlyInAnyOrder(a, b, c);
        assertThat(r.leftoverBank()).containsExactly(line);
    }

    @Test
    void twoUnpaidTxnsIsBeyondTheBound() {
        var a = ours("m_x", "SALE", 1_000, DAY);
        var b = ours("m_x", "SALE", 2_000, DAY);
        var c = ours("m_x", "SALE", 4_000, DAY);
        var line = payout("m_x", "SALE", 4_000, DAY);          // a + b missing: that's a subset search, not ours

        RuleResult r = rule.apply(List.of(a, b, c), List.of(line));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverBank()).containsExactly(line);
    }

    @Test
    void theBankPayingMoreThanTheGroupIsNoMatch() {
        var a = ours("m_x", "SALE", 1_000, DAY);
        var line = payout("m_x", "SALE", 1_200, DAY);

        RuleResult r = rule.apply(List.of(a), List.of(line));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverInternal()).containsExactly(a);
        assertThat(r.leftoverBank()).containsExactly(line);
    }

    @Test
    void onlyTheSameMerchantTypeAndDateFormAGroup() {
        var mine = ours("m_x", "SALE", 1_000, DAY);
        var otherMerchant = ours("m_y", "SALE", 1_000, DAY);
        var refund = ours("m_x", "REFUND", 1_000, DAY);
        var nextDay = ours("m_x", "SALE", 1_000, DAY.plusDays(1));
        var noMerchant = ours(null, "SALE", 1_000, DAY);
        var line = payout("m_x", "SALE", 1_000, DAY);

        RuleResult r = rule.apply(List.of(mine, otherMerchant, refund, nextDay, noMerchant), List.of(line));

        assertThat(r.matches()).containsExactly(new RuleResult.Match(mine, line, PayoutRule.WHOLE_GROUP));
        assertThat(r.leftoverInternal()).containsExactlyInAnyOrder(otherMerchant, refund, nextDay, noMerchant);
    }

    @Test
    void linesThatAreNotPayoutsAreLeftAlone() {
        var a = ours("m_x", "SALE", 1_000, DAY);
        var itemized = new BankLine(IDS.getAndIncrement(), "pay_zz", "SALE", 1_000, DAY, null);
        var noRef = new BankLine(IDS.getAndIncrement(), null, "SALE", 1_000, DAY, null);

        RuleResult r = rule.apply(List.of(a), List.of(itemized, noRef));

        assertThat(r.matches()).isEmpty();
        assertThat(r.leftoverBank()).containsExactlyInAnyOrder(itemized, noRef);
    }

    @Test
    void aTxnIsPaidByOneLineOnlyBiggestLineFirst() {
        // the bank split the day into two payouts (say, the 2nd one was delayed): 3,000 + the late 500
        var a = ours("m_x", "SALE", 1_000, DAY);
        var b = ours("m_x", "SALE", 2_000, DAY);
        var late = ours("m_x", "SALE", 500, DAY);
        var small = payout("m_x", "SALE", 500, DAY);
        var big = payout("m_x", "SALE", 3_000, DAY);

        RuleResult r = rule.apply(List.of(a, b, late), List.of(small, big));

        // big first: the group is 3,500, too big by exactly one txn (late) → a, b. Then small: what's left is {late}.
        assertThat(r.matches()).containsExactlyInAnyOrder(
                new RuleResult.Match(a, big, PayoutRule.ALL_BUT_ONE),
                new RuleResult.Match(b, big, PayoutRule.ALL_BUT_ONE),
                new RuleResult.Match(late, small, PayoutRule.WHOLE_GROUP));
        assertThat(r.leftoverInternal()).isEmpty();
        assertThat(r.leftoverBank()).isEmpty();
    }

    @Test
    void largeGroupStaysFast() {
        List<InternalTxn> internal = new ArrayList<>();
        long sum = 0;
        for (int i = 0; i < 50_000; i++) {
            var t = ours("m_big", "SALE", 100 + i, DAY);
            internal.add(t);
            sum += t.amount();
        }
        long unpaid = internal.get(31_337).amount();
        var line = payout("m_big", "SALE", sum - unpaid, DAY);

        long start = System.nanoTime();
        RuleResult r = rule.apply(internal, List.of(line));
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertThat(r.matches()).hasSize(49_999);
        assertThat(r.leftoverInternal()).containsExactly(internal.get(31_337));
        assertThat(millis).as("O(n), not 2ⁿ").isLessThan(2_000);
    }
}
