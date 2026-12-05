package com.recon.ledger.idempotency;

/** The HTTP response we gave the first time, kept so a retry gets exactly the same answer. */
public record StoredResponse(int status, String body) {
}
