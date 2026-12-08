package com.recon.ledger.domain;

/**
 * Percentages of money, in basis points (1 bp = 0.01%, 10,000 bp = 100%), rounded HALF_UP to whole paise.
 *
 * <p>Example: 1.75% of ₹999.99 = 99,999 × 175 / 10,000 = 1749.9825 paise → 1750.
 */
public final class Fees {

    public static final int BPS_PER_WHOLE = 10_000;

    private Fees() {
    }

    /**
     * {@code amount × bps / 10,000}, rounded HALF_UP (0.5 goes up).
     *
     * @throws IllegalArgumentException if amount is negative or bps is outside 0..10,000
     * @throws ArithmeticException      if the calculation would overflow a long
     */
    public static long percentOf(long amount, int bps) {
        if (amount < 0) throw new IllegalArgumentException("amount must be >= 0, was " + amount);
        if (bps < 0 || bps > 10000) throw new IllegalArgumentException("bps must be 0..10000, was " + bps);

        long scaled = Math.multiplyExact(amount, bps);    // amount × bps, throws on overflow
        long whole = scaled / BPS_PER_WHOLE;               // whole paise
        long rest  = scaled % BPS_PER_WHOLE;               // the leftover part, 0..9999
        return rest >= 5000 ? whole + 1 : whole;           // HALF_UP
    }
}
