package com.recon.recon.classify;

import java.time.LocalTime;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * What our contract with the bank says it may charge, and when its business day ends. Recon's own copy of the
 * terms (from config), so it can check the bank's numbers instead of trusting them.
 *
 * @param feeBps     the acquiring fee on a SALE, in basis points (40 = 0.40%); no fee on refunds or chargebacks
 * @param gstPercent GST on that fee
 * @param cutoff     the bank's end of day: payments after it are in the NEXT day's file
 */
@ConfigurationProperties("recon.bank")
public record BankFeeSchedule(int feeBps, int gstPercent, LocalTime cutoff) {

    /** The fee in paise, truncated as the bank does: {@code expectedFee(99_999, "SALE") → 399}. */
    public long expectedFee(long gross, String type) {
        return type.equals("SALE") ? gross * feeBps / 10_000 : 0;
    }

    /** GST on the fee, truncated: {@code expectedGst(399) → 71}. */
    public long expectedGst(long fee) {
        return fee * gstPercent / 100;
    }

    /**
     * ✍️ Is the bank short by EXACTLY the fee + GST it should have charged on our amount? Then it reported its
     * net as if it were the gross: an MDR deduction, not a lost payment.
     *
     * @param ourAmount  what our books say (paise)
     * @param bankAmount what the bank's line says (paise)
     */
    public boolean gapIsTheFee(long ourAmount, long bankAmount, String type) {
        long fee = ____1____(ourAmount, type);
        long gst = expectedGst(____2____);
        long gap = ourAmount ____3____ bankAmount;
        return gap > 0 && gap == ____4____;
    }
}
