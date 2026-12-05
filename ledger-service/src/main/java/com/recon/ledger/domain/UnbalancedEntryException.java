package com.recon.ledger.domain;

/** Thrown when an entry would create or destroy money: it breaks the double-entry rule. */
public class UnbalancedEntryException extends RuntimeException {

    public UnbalancedEntryException(String message) {
        super(message);
    }
}
