package com.recon.banksim;

/**
 * How messy the file should be.
 *
 * @param missingRate    share of transactions left out of the file
 * @param duplicateRate  share sent twice
 * @param delayedRate    share settled later than T+1
 * @param mangledRefRate share where the bank writes its OWN reference (HDFCREF…), so our paymentId is lost
 * @param dateShiftRate  share the bank dates one day later (its business day ends at 23:00, ours at midnight)
 * @param batchSize      at most this many rows per payout (UTR)
 * @param seed           same seed → same file
 */
public record MessConfig(double missingRate, double duplicateRate, double delayedRate,
                         double mangledRefRate, double dateShiftRate, int batchSize, long seed) {

    /** Every kind of mess, at realistic rates. */
    public static MessConfig realistic(long seed) {
        return new MessConfig(0.01, 0.005, 0.02, 0.01, 0.01, 500, seed);
    }

    /** Only what exact matching can explain (M6): missing, duplicated, delayed. */
    public static MessConfig exactOnly(long seed) {
        return new MessConfig(0.01, 0.005, 0.02, 0, 0, 500, seed);
    }
}
