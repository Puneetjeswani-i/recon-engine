package com.recon.simulator;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param count           how many messages to send
 * @param rate            messages per second; 0 = as fast as possible
 * @param merchants       merchant ids to use (they need pricing in the ledger, or the events go to the DLT)
 * @param refundRatio     share of messages that are refunds of an earlier capture
 * @param chargebackRatio share that are chargebacks
 * @param duplicateRatio  share that re-send an earlier message unchanged (what a retrying producer does)
 * @param seed            same seed → same traffic; 0 = random every run
 */
@ConfigurationProperties("sim")
public record SimulatorProperties(
        int count,
        double rate,
        List<String> merchants,
        double refundRatio,
        double chargebackRatio,
        double duplicateRatio,
        long seed) {
}
