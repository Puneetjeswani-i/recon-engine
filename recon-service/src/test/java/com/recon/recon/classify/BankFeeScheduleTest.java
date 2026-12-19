package com.recon.recon.classify;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class BankFeeScheduleTest {

    final BankFeeSchedule fees = new BankFeeSchedule(40, 18, LocalTime.of(23, 0));

    @Test
    void feeIsPointFourPercentOfASaleAndGstIsEighteenPercentOfTheFee() {
        assertThat(fees.expectedFee(1_000_000, "SALE")).isEqualTo(4_000);     // ₹10,000 → ₹40
        assertThat(fees.expectedGst(4_000)).isEqualTo(720);                   // ₹40 → ₹7.20
        assertThat(fees.expectedFee(99_999, "SALE")).isEqualTo(399);          // 399.996, truncated like the bank
        assertThat(fees.expectedFee(1_000_000, "REFUND")).isZero();
    }

    @Test
    void aBankShortByExactlyFeePlusGstIsAnMdrDeduction() {
        assertThat(fees.gapIsTheFee(1_000_000, 995_280, "SALE")).isTrue();    // 10,000 − 40 − 7.20
    }

    @Test
    void anyOtherGapIsNot() {
        assertThat(fees.gapIsTheFee(1_000_000, 995_281, "SALE")).as("a paisa off").isFalse();
        assertThat(fees.gapIsTheFee(1_000_000, 996_000, "SALE")).as("fee without GST").isFalse();
        assertThat(fees.gapIsTheFee(1_000_000, 1_004_720, "SALE")).as("bank HIGHER by the same amount").isFalse();
        assertThat(fees.gapIsTheFee(1_000_000, 1_000_000, "SALE")).as("no gap").isFalse();
        assertThat(fees.gapIsTheFee(500_000, 500_000, "REFUND")).as("no fee on refunds, so no gap").isFalse();
    }
}
