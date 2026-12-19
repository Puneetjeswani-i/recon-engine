package com.recon.recon.classify;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class RulesClassifierTest {

    final RulesClassifier rules = new RulesClassifier();

    @Test
    void eachTextbookBreakGetsItsCause() {
        assertThat(rules.classify(Breaks.mdrOurSide()).category()).isEqualTo(BreakCategory.MDR_DEDUCTION);
        assertThat(rules.classify(Breaks.mdrBankSide()).category()).isEqualTo(BreakCategory.MDR_DEDUCTION);
        assertThat(rules.classify(Breaks.pendingRefund()).category()).isEqualTo(BreakCategory.REFUND_PENDING);
        assertThat(rules.classify(Breaks.duplicate()).category()).isEqualTo(BreakCategory.DUPLICATE);
        assertThat(rules.classify(Breaks.afterCutoff()).category()).isEqualTo(BreakCategory.TIMING);
        assertThat(rules.classify(Breaks.neverPaid()).category()).isEqualTo(BreakCategory.UNKNOWN);
    }

    @Test
    void aLatePaymentIsNotTimingOnceTomorrowsFileIsInAndStillMissing() {
        var lateButFileIn = new Evidence(7, "UNMATCHED_INTERNAL", "SALE", 77_700, "pay_f6", Breaks.DAY, null, false,
                LocalTime.of(23, 41), true, true);
        assertThat(rules.classify(lateButFileIn).category()).isEqualTo(BreakCategory.UNKNOWN);
    }
}
