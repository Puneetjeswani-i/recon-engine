package com.recon.banksim;

import java.util.Set;

/**
 * How messy the file should be.
 *
 * @param missingRate         share of transactions left out of the file
 * @param duplicateRate       share sent twice
 * @param delayedRate         share settled later than T+1
 * @param mangledRefRate      share where the bank writes its OWN reference (HDFCREF…), so our paymentId is lost
 * @param dateShiftRate       share the bank dates one day later (its business day ends at 23:00, ours at midnight)
 * @param aggregatedMerchants merchants the bank reports as ONE line per (type, txn date) instead of per payment.
 *                            For them only "missing" applies per payment; a delay hits the whole line.
 * @param batchSize           at most this many rows per payout (UTR)
 * @param seed                same seed → same file
 */
public record MessConfig(double missingRate, double duplicateRate, double delayedRate,
                         double mangledRefRate, double dateShiftRate, Set<String> aggregatedMerchants,
                         int batchSize, long seed) {

    public MessConfig {
        aggregatedMerchants = Set.copyOf(aggregatedMerchants);
    }

    /** Without aggregated merchants. */
    public MessConfig(double missingRate, double duplicateRate, double delayedRate,
                      double mangledRefRate, double dateShiftRate, int batchSize, long seed) {
        this(missingRate, duplicateRate, delayedRate, mangledRefRate, dateShiftRate, Set.of(), batchSize, seed);
    }

    /** Every per-payment kind of mess, at realistic rates. */
    public static MessConfig realistic(long seed) {
        return new MessConfig(0.01, 0.005, 0.02, 0.01, 0.01, 500, seed);
    }

    /** Only what exact matching can explain (M6): missing, duplicated, delayed. */
    public static MessConfig exactOnly(long seed) {
        return new MessConfig(0.01, 0.005, 0.02, 0, 0, 500, seed);
    }

    /** The same mess, and these merchants get one line per payout. */
    public MessConfig aggregating(String... merchants) {
        return new MessConfig(missingRate, duplicateRate, delayedRate, mangledRefRate, dateShiftRate,
                Set.of(merchants), batchSize, seed);
    }
}
