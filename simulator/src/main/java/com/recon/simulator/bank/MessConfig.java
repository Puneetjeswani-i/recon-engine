package com.recon.simulator.bank;

/**
 * How messy the file should be.
 *
 * @param missingRate   share of transactions left out of the file
 * @param duplicateRate share sent twice
 * @param delayedRate   share settled later than T+1
 * @param batchSize     at most this many rows per payout (UTR)
 * @param seed          same seed → same file
 */
public record MessConfig(double missingRate, double duplicateRate, double delayedRate, int batchSize, long seed) {

    public static MessConfig realistic(long seed) {
        return new MessConfig(0.01, 0.005, 0.02, 500, seed);
    }
}
