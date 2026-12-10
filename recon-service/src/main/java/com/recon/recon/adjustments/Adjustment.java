package com.recon.recon.adjustments;

import java.time.Instant;

/** One proposed correction. Status: PROPOSED → APPROVED → POSTED, or PROPOSED → REJECTED / CANCELLED. */
public record Adjustment(long id, long breakId, AdjustmentType type, long amount, String currency, String reason,
                         String status, long makerId, Long checkerId, String decisionNote, Long ledgerEntryId,
                         Instant createdAt, Instant decidedAt, Instant postedAt) {

    /**
     * ✍️ The four-eyes rule, in the domain: may this user approve or reject this adjustment?
     * <ul>
     *   <li>only a PROPOSED adjustment can be decided ({@link AdjustmentConflictException} otherwise);</li>
     *   <li>never by the user who proposed it ({@link SelfApprovalException}), whatever roles they have.</li>
     * </ul>
     * The caller passes the id from the VERIFIED token. Roles were already checked at the endpoint; this is the
     * rule a role can't express, because it's about THIS record.
     */
    public void checkCanBeDecidedBy(long userId) {
        if (!status.equals("PROPOSED")) {
            throw new AdjustmentConflictException("adjustment " + id + " is " + status);
        }
        if (userId == makerId) {
            throw new SelfApprovalException(id, userId);
        }
    }
}
