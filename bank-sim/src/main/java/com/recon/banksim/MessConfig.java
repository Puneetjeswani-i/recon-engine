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
 * @param feeAsNetRate        share the bank reports with its fee already taken off, as if that were the full
 *                            amount: gross = net, fee 0 (M10: an MDR deduction)
 * @param refundPendingRate   share of REFUNDS the bank hasn't processed yet, so they're not in this file
 * @param lateCutoffRate      share posted after the bank's 23:00 cut-off that the bank puts in TOMORROW's file,
 *                            not this one
 */
public record MessConfig(double missingRate, double duplicateRate, double delayedRate,
                         double mangledRefRate, double dateShiftRate, Set<String> aggregatedMerchants,
                         int batchSize, long seed, double feeAsNetRate, double refundPendingRate,
                         double lateCutoffRate) {

    public MessConfig {
        aggregatedMerchants = Set.copyOf(aggregatedMerchants);
    }

    /** Without the M10 kinds. */
    public MessConfig(double missingRate, double duplicateRate, double delayedRate, double mangledRefRate,
                      double dateShiftRate, Set<String> aggregatedMerchants, int batchSize, long seed) {
        this(missingRate, duplicateRate, delayedRate, mangledRefRate, dateShiftRate, aggregatedMerchants, batchSize,
                seed, 0, 0, 0);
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
                Set.of(merchants), batchSize, seed, feeAsNetRate, refundPendingRate, lateCutoffRate);
    }

    /**
     * M10: every kind of break a classifier should tell apart, at rates high enough for an eval set of a few
     * hundred breaks from a few thousand transactions. Nothing that recon matches anyway (no mangled refs, shifts
     * or delays), so every injected issue becomes a break.
     */
    public static MessConfig forClassifier(long seed) {
        return new MessConfig(0.02, 0.02, 0, 0, 0, Set.of(), 500, seed, 0.02, 0.25, 0.02);
    }
}
