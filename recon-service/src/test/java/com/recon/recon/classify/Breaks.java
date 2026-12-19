package com.recon.recon.classify;

import java.time.LocalDate;
import java.time.LocalTime;

/** One textbook break per cause, for classifier tests. */
final class Breaks {

    static final LocalDate DAY = LocalDate.of(2031, 5, 6);

    private Breaks() {
    }

    static Evidence mdrOurSide() {
        return new Evidence(1, "UNMATCHED_INTERNAL", "SALE", 1_000_000, "pay_a1", DAY, 995_280L, true, LocalTime.of(14, 12), false, false);
    }

    static Evidence mdrBankSide() {
        return new Evidence(2, "UNMATCHED_BANK", "SALE", 995_280, "pay_a1", DAY, 1_000_000L, true, null, false, false);
    }

    static Evidence pendingRefund() {
        return new Evidence(3, "UNMATCHED_INTERNAL", "REFUND", 250_000, "pay_b2", DAY, null, false, LocalTime.of(11, 3), false, false);
    }

    static Evidence duplicate() {
        return new Evidence(4, "DUPLICATE", "SALE", 410_000, "pay_c3", DAY, null, false, null, false, false);
    }

    static Evidence afterCutoff() {
        return new Evidence(5, "UNMATCHED_INTERNAL", "SALE", 77_700, "pay_d4", DAY, null, false, LocalTime.of(23, 41), true, false);
    }

    static Evidence neverPaid() {
        return new Evidence(6, "UNMATCHED_INTERNAL", "SALE", 120_000, "pay_e5", DAY, null, false, LocalTime.of(10, 30), false, true);
    }
}
