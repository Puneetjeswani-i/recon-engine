package com.recon.ledger.domain;

import static com.recon.ledger.domain.Posting.credit;
import static com.recon.ledger.domain.Posting.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * Spec for the ✍️ double-entry rule in {@link JournalEntry#requireBalanced}.
 *
 * <p>Step 3: delete the @Disabled line below, run the tests (they go red), then make them all green.
 * Command: ./mvnw -pl ledger-service -am test -Dtest=JournalEntryTest -Dsurefire.failIfNoSpecifiedTests=false
 */
@Disabled("✍️ M1 step 3: delete this line, then make every test pass")
class JournalEntryTest {

    // Account ids as seeded in V2 (order of insertion).
    static final long BANK = 1, MERCHANT_PAYABLE = 2, CUSTOMER_PAYABLE = 3, GST_PAYABLE = 4, PG_FEES = 5;

    // ── valid entries ────────────────────────────────────────────────────────

    @Test
    void acceptsSimpleTwoPostingEntry() {
        var entry = JournalEntry.of("capture", "pay_1", List.of(
                debit(BANK, 100_000, "INR"),
                credit(MERCHANT_PAYABLE, 100_000, "INR")));

        assertThat(entry.postings()).hasSize(2);
    }

    @Test
    void acceptsOneDebitSplitIntoManyCredits() {
        // ₹1000 capture split three ways: merchant 976.40 + our fee 20.00 + GST 3.60
        var entry = JournalEntry.of("capture with fees", "pay_2", List.of(
                debit(BANK, 100_000, "INR"),
                credit(MERCHANT_PAYABLE, 97_640, "INR"),
                credit(PG_FEES, 2_000, "INR"),
                credit(GST_PAYABLE, 360, "INR")));

        assertThat(entry.postings()).hasSize(4);
    }

    @Test
    void acceptsTwoCurrenciesWhenEachBalancesOnItsOwn() {
        assertThat(JournalEntry.of("fx", null, List.of(
                debit(BANK, 8_400, "INR"),
                credit(MERCHANT_PAYABLE, 8_400, "INR"),
                debit(BANK, 100, "USD"),
                credit(MERCHANT_PAYABLE, 100, "USD")))).isNotNull();
    }

    // ── the two halves of the rule ───────────────────────────────────────────

    @Test
    void rejectsEntryOffByOnePaisa() {
        assertThatThrownBy(() -> JournalEntry.of("off by one", null, List.of(
                debit(BANK, 100_000, "INR"),
                credit(MERCHANT_PAYABLE, 99_999, "INR"))))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    @Test
    void rejectsSinglePosting() {
        assertThatThrownBy(() -> JournalEntry.of("lonely", null, List.of(
                debit(BANK, 100_000, "INR"))))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    @Test
    void rejectsNoPostings() {
        assertThatThrownBy(() -> JournalEntry.of("empty", null, List.of()))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    @Test
    void rejectsOnlyDebits() {
        assertThatThrownBy(() -> JournalEntry.of("all debits", null, List.of(
                debit(BANK, 500, "INR"),
                debit(PG_FEES, 500, "INR"))))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    // ── per currency (your Q4) ───────────────────────────────────────────────

    @Test
    void rejectsMixedCurrenciesEvenWhenTheNumbersMatch() {
        // 100 = 100 overall, but ₹100 is not $100.
        assertThatThrownBy(() -> JournalEntry.of("mixed", null, List.of(
                debit(BANK, 100, "INR"),
                credit(MERCHANT_PAYABLE, 100, "USD"))))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    @Test
    void rejectsWhenOneCurrencyBalancesButAnotherDoesNot() {
        assertThatThrownBy(() -> JournalEntry.of("half ok", null, List.of(
                debit(BANK, 8_400, "INR"),
                credit(MERCHANT_PAYABLE, 8_400, "INR"),
                debit(BANK, 100, "USD"),
                credit(MERCHANT_PAYABLE, 99, "USD"))))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    // ── the sneaky one ───────────────────────────────────────────────────────

    @Test
    void rejectsEntryThatOnlyLooksBalancedBecauseOfLongOverflow() {
        // True sums: debits = 3 × Long.MAX_VALUE, credits = Long.MAX_VALUE - 2. Wildly unbalanced.
        // But a naive `long` sum of the debits wraps around past Long.MAX_VALUE and lands on exactly
        // Long.MAX_VALUE - 2, so `debits == credits` would say "balanced" and create money.
        // Either refusing the overflow (ArithmeticException) or reporting it unbalanced is acceptable.
        assertThatThrownBy(() -> JournalEntry.of("overflow", null, List.of(
                debit(BANK, Long.MAX_VALUE, "INR"),
                debit(BANK, Long.MAX_VALUE, "INR"),
                debit(BANK, Long.MAX_VALUE, "INR"),
                credit(MERCHANT_PAYABLE, Long.MAX_VALUE - 2, "INR"))))
                .isInstanceOfAny(UnbalancedEntryException.class, ArithmeticException.class);
    }

    // ── immutability ─────────────────────────────────────────────────────────

    @Test
    void postingsCannotBeChangedAfterTheEntryIsBuilt() {
        var postings = new java.util.ArrayList<>(List.of(
                debit(BANK, 100, "INR"),
                credit(MERCHANT_PAYABLE, 100, "INR")));
        var entry = JournalEntry.of("defensive copy", null, postings);

        postings.add(debit(BANK, 1_000_000, "INR")); // tamper with the original list

        assertThat(entry.postings()).hasSize(2);
        assertThatThrownBy(() -> entry.postings().add(debit(BANK, 1, "INR")))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
