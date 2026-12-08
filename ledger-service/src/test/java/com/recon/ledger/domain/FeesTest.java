package com.recon.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class FeesTest {

    @Test
    void wholeResultsNeedNoRounding() {
        assertThat(Fees.percentOf(100_000, 200)).isEqualTo(2_000);   // 2% of ₹1000 = ₹20
        assertThat(Fees.percentOf(2_000, 1_800)).isEqualTo(360);     // 18% GST on ₹20 = ₹3.60
    }

    @Test
    void fractionsRoundToNearestPaisa() {
        assertThat(Fees.percentOf(99_999, 175)).isEqualTo(1_750);    // 1749.9825 → up
        assertThat(Fees.percentOf(1_001, 175)).isEqualTo(18);        // 17.5175   → up
        assertThat(Fees.percentOf(1_000, 1_234)).isEqualTo(123);     // 123.4     → down
    }

    @Test
    void exactlyHalfRoundsUp() {
        assertThat(Fees.percentOf(1, 5_000)).isEqualTo(1);           // 0.5  → 1
        assertThat(Fees.percentOf(3, 5_000)).isEqualTo(2);           // 1.5  → 2
        assertThat(Fees.percentOf(10, 500)).isEqualTo(1);            // 0.5  → 1
    }

    @Test
    void justBelowHalfRoundsDown() {
        assertThat(Fees.percentOf(1, 4_999)).isEqualTo(0);           // 0.4999 → 0
        assertThat(Fees.percentOf(10, 450)).isEqualTo(0);            // 0.45   → 0
        assertThat(Fees.percentOf(10_000, 4_999)).isEqualTo(4_999);  // whole
    }

    @Test
    void edges() {
        assertThat(Fees.percentOf(0, 175)).isZero();
        assertThat(Fees.percentOf(12_345, 0)).isZero();
        assertThat(Fees.percentOf(12_345, 10_000)).isEqualTo(12_345); // 100%
    }

    @Test
    void rejectsBadInput() {
        assertThatThrownBy(() -> Fees.percentOf(-1, 175)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Fees.percentOf(100, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Fees.percentOf(100, 10_001)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overflowThrowsInsteadOfWrapping() {
        assertThatThrownBy(() -> Fees.percentOf(Long.MAX_VALUE, 175)).isInstanceOf(ArithmeticException.class);
    }

    /**
     * amount × bps lands EXACTLY on Long.MAX_VALUE (Long.MAX_VALUE = 6,223 × 1,482,142,380,982,609).
     * The answer (MAX / 10,000 = 922,337,203,685,477.5807 → 922,337,203,685,478) fits easily in a long,
     * so throwing here would be a false alarm. Rounding must not need any room ABOVE amount × bps.
     */
    @Test
    void roundingNeedsNoHeadroomAboveTheProduct() {
        long amount = Long.MAX_VALUE / 6_223;
        assertThat(amount * 6_223).isEqualTo(Long.MAX_VALUE);           // the setup really is exact
        assertThat(Fees.percentOf(amount, 6_223)).isEqualTo(922_337_203_685_478L);
    }
}
