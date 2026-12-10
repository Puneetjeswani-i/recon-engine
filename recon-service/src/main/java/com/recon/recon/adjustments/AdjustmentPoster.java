package com.recon.recon.adjustments;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends APPROVED adjustments to the ledger, outside any database transaction. If the ledger is down, the
 * adjustment just stays APPROVED and {@link #retryWaiting()} tries again later; the Idempotency-Key makes
 * "maybe it got there, maybe not" safe to retry.
 */
@Component
public class AdjustmentPoster {

    private static final Logger log = LoggerFactory.getLogger(AdjustmentPoster.class);

    private final AdjustmentService adjustments;
    private final LedgerClient ledger;

    public AdjustmentPoster(AdjustmentService adjustments, LedgerClient ledger) {
        this.adjustments = adjustments;
        this.ledger = ledger;
    }

    /** @return true if the adjustment is POSTED now */
    public boolean post(long id) {
        Adjustment a = adjustments.get(id);
        if (!a.status().equals("APPROVED")) {
            return a.status().equals("POSTED");
        }
        long entryId;
        try {
            entryId = ledger.post(a);
        } catch (RuntimeException e) {
            log.warn("adjustment {} not posted yet, will retry: {}", id, e.toString());
            adjustments.recordPostFailure(id, e.toString());
            return false;
        }
        adjustments.markPosted(id, entryId);
        return true;
    }

    @Scheduled(fixedDelayString = "${recon.adjustments.retry-interval:PT30S}",
            initialDelayString = "${recon.adjustments.retry-interval:PT30S}")
    public void retryWaiting() {
        adjustments.waitingForLedger().forEach(this::post);
    }
}
