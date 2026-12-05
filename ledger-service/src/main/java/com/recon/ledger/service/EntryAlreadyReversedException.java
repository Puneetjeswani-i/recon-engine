package com.recon.ledger.service;

public class EntryAlreadyReversedException extends RuntimeException {

    public EntryAlreadyReversedException(long entryId) {
        super("journal entry " + entryId + " has already been reversed");
    }
}
