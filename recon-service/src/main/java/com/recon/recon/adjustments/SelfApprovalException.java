package com.recon.recon.adjustments;

/** The four-eyes rule: the person who proposed an adjustment can't also decide it. */
public class SelfApprovalException extends RuntimeException {
    public SelfApprovalException(long adjustmentId, long userId) {
        super("user " + userId + " proposed adjustment " + adjustmentId + " and can't also decide it");
    }
}
