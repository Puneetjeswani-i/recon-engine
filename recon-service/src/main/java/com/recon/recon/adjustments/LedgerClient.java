package com.recon.recon.adjustments;

/** Posts an approved adjustment to the ledger. Must be safe to call again for the same adjustment. */
public interface LedgerClient {

    /** @return the ledger's journal entry id (the same id again if this adjustment was already posted) */
    long post(Adjustment adjustment);
}
