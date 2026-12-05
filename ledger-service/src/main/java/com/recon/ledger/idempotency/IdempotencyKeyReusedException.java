package com.recon.ledger.idempotency;

/** The client sent a key it already used, but with a different request body: almost certainly a client bug. */
public class IdempotencyKeyReusedException extends RuntimeException {

    public IdempotencyKeyReusedException(String key) {
        super("Idempotency-Key '" + key + "' was already used with a different request body");
    }
}
