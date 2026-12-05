package com.recon.ledger.service;

public class EntryNotFoundException extends RuntimeException {

    public EntryNotFoundException(long entryId) {
        super("journal entry not found: " + entryId);
    }
}
