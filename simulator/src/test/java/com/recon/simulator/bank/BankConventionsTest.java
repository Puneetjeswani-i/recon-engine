package com.recon.simulator.bank;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BankConventionsTest {

    static final LocalDate MON = LocalDate.of(2026, 12, 7);
    static final LocalDate TUE = MON.plusDays(1);
    static final LocalDate WED = MON.plusDays(2);
    static final LocalDate THU = MON.plusDays(3);
    static final LocalDate FRI = MON.plusDays(4);
    static final LocalDate SAT = MON.plusDays(5);
    static final LocalDate SUN = MON.plusDays(6);
    static final LocalDate NEXT_MON = MON.plusDays(7);
    static final LocalDate NEXT_TUE = MON.plusDays(8);
    static final LocalDate NEXT_WED = MON.plusDays(9);

    // ── bankRef ──────────────────────────────────────────────────────────────

    @Test
    void bankRefHasBankPrefixDateAndUpperCasedPaymentId() {
        assertThat(BankConventions.bankRef("pay_3f2a9c", LocalDate.of(2026, 12, 8))).isEqualTo("HDFC/261208/3F2A9C");
        assertThat(BankConventions.bankRef("pay_0a1b-ff", LocalDate.of(2027, 1, 31))).isEqualTo("HDFC/270131/0A1B-FF");
    }

    // ── settlementDate ───────────────────────────────────────────────────────

    @Test
    void normalSettlementIsTheNextBusinessDay() {
        var any = new Random(1);
        assertThat(BankConventions.settlementDate(MON, false, any)).isEqualTo(TUE);
        assertThat(BankConventions.settlementDate(THU, false, any)).isEqualTo(FRI);
        assertThat(BankConventions.settlementDate(FRI, false, any)).isEqualTo(NEXT_MON);
        assertThat(BankConventions.settlementDate(SAT, false, any)).isEqualTo(NEXT_MON);
        assertThat(BankConventions.settlementDate(SUN, false, any)).isEqualTo(NEXT_MON);
    }

    @Test
    void delayedSettlementIsOneOrTwoMoreBusinessDays() {
        assertThat(delayedOutcomes(MON)).containsExactlyInAnyOrder(WED, THU);
        assertThat(delayedOutcomes(THU)).containsExactlyInAnyOrder(NEXT_MON, NEXT_TUE);   // skips Sat + Sun
        assertThat(delayedOutcomes(FRI)).containsExactlyInAnyOrder(NEXT_TUE, NEXT_WED);
    }

    @Test
    void neverSettlesOnAWeekend() {
        var random = new Random(7);
        for (int d = 0; d < 400; d++) {
            LocalDate txn = MON.plusDays(d);
            for (boolean delayed : new boolean[] {false, true}) {
                LocalDate s = BankConventions.settlementDate(txn, delayed, random);
                assertThat(s.getDayOfWeek()).as("%s delayed=%s → %s", txn, delayed, s)
                        .isNotIn(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY);
                assertThat(s).isAfter(txn);
            }
        }
    }

    private static Set<LocalDate> delayedOutcomes(LocalDate txn) {
        var random = new Random(3);
        Set<LocalDate> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            seen.add(BankConventions.settlementDate(txn, true, random));
        }
        return seen;
    }

    // ── fee and GST ──────────────────────────────────────────────────────────

    @Test
    void feeIsTruncatedFortyBasisPointsOnSalesOnly() {
        assertThat(BankConventions.bankFee(100_000, "SALE")).isEqualTo(400);
        assertThat(BankConventions.bankFee(99_999, "SALE")).isEqualTo(399);    // 399.996 → 399, not 400
        assertThat(BankConventions.bankFee(249, "SALE")).isEqualTo(0);         // 0.996 → 0
        assertThat(BankConventions.bankFee(250, "SALE")).isEqualTo(1);
        assertThat(BankConventions.bankFee(99_999, "REFUND")).isZero();
        assertThat(BankConventions.bankFee(99_999, "CHARGEBACK")).isZero();
    }

    @Test
    void gstIsTruncatedEighteenPercentOfTheFee() {
        assertThat(BankConventions.bankGst(399)).isEqualTo(71);    // 71.82 → 71
        assertThat(BankConventions.bankGst(400)).isEqualTo(72);
        assertThat(BankConventions.bankGst(5)).isZero();           // 0.9 → 0
        assertThat(BankConventions.bankGst(0)).isZero();
    }

    // ── rupees ───────────────────────────────────────────────────────────────

    @Test
    void rupeesHaveExactlyTwoDecimals() {
        assertThat(BankConventions.rupees(123_450)).isEqualTo("1234.50");
        assertThat(BankConventions.rupees(5)).isEqualTo("0.05");
        assertThat(BankConventions.rupees(50)).isEqualTo("0.50");
        assertThat(BankConventions.rupees(0)).isEqualTo("0.00");
        assertThat(BankConventions.rupees(100)).isEqualTo("1.00");
        assertThat(BankConventions.rupees(123_456_789)).isEqualTo("1234567.89");
    }
}
