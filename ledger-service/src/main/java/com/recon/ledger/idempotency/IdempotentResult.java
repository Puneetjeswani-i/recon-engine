package com.recon.ledger.idempotency;

/** @param replayed true if this is a stored response from an earlier request with the same key */
public record IdempotentResult(StoredResponse response, boolean replayed) {
}
