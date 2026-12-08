package com.recon.simulator.bank;

import java.time.LocalDate;
import java.util.random.RandomGenerator;

/**
 * ✍️ How "HDFC" (our pretend bank) writes things. Each rule is deliberately different from how the ledger
 * does it, because that's what real bank files look like. Spec + examples in each method; tests in
 * BankConventionsTest.
 */
public final class BankConventions {

    /** The bank's acquiring fee on a SALE: 0.40%. No fee on refunds or chargebacks. */
    public static final int BANK_FEE_BPS = 40;

    /** GST on the bank's fee: 18%. */
    public static final int BANK_GST_PERCENT = 18;

    private BankConventions() {
    }

    /**
     * The bank's reference for a transaction: {@code HDFC/<yyMMdd of txnDate>/<paymentId without "pay_", UPPER CASE>}.
     * <pre>bankRef("pay_3f2a9c", 2026-12-08)  →  "HDFC/261208/3F2A9C"</pre>
     * Recon (M5 import) will have to undo this to find our paymentId again.
     */
    public static String bankRef(String paymentId, LocalDate txnDate) {
        // ✍️ your turn
        throw new UnsupportedOperationException("not written yet");
    }

    /**
     * When the bank pays out: T+1, i.e. the next day, but banks don't settle on Saturday or Sunday, so a
     * date that lands on a weekend moves to the following Monday. A DELAYED row settles 1 or 2 more
     * BUSINESS days (Mon–Fri) after that, picked at random.
     * <pre>
     *   Mon 2026-12-07 → Tue 2026-12-08          delayed: Wed 12-09 or Thu 12-10
     *   Fri 2026-12-11 → Sat? no → Mon 2026-12-14   delayed: Tue 12-15 or Wed 12-16
     *   Sat 2026-12-12 → Sun? no → Mon 2026-12-14
     *   Thu 2026-12-10 → Fri 2026-12-11          delayed: Mon 12-14 or Tue 12-15 (skips the weekend)
     * </pre>
     */
    public static LocalDate settlementDate(LocalDate txnDate, boolean delayed, RandomGenerator random) {
        // ✍️ your turn
        throw new UnsupportedOperationException("not written yet");
    }

    /**
     * The bank's fee in paise: {@link #BANK_FEE_BPS} of gross for a SALE, TRUNCATED (the bank just drops the
     * fraction; our ledger rounds HALF_UP, so the two can differ by a paisa). 0 for REFUND and CHARGEBACK.
     * <pre>bankFee(99_999, "SALE") → 399   (399.996 truncated)
     *      bankFee(99_999, "REFUND") → 0</pre>
     */
    public static long bankFee(long gross, String type) {
        // ✍️ your turn
        throw new UnsupportedOperationException("not written yet");
    }

    /** GST on the bank's fee: {@link #BANK_GST_PERCENT}% of it, truncated. {@code bankGst(399) → 71} (71.82). */
    public static long bankGst(long fee) {
        // ✍️ your turn
        throw new UnsupportedOperationException("not written yet");
    }

    /**
     * Paise as the bank writes them: rupees with exactly 2 decimals, no thousands separators.
     * <pre>123450 → "1234.50"     5 → "0.05"     0 → "0.00"     100 → "1.00"</pre>
     */
    public static String rupees(long paise) {
        // ✍️ your turn
        throw new UnsupportedOperationException("not written yet");
    }
}
