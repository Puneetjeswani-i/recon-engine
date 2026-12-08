package com.recon.recon.settlement;

/** A line that can't be parsed. Skippable: it goes to settlement_rejects and the import goes on. */
public class InvalidLineException extends RuntimeException {
    public InvalidLineException(String reason) {
        super(reason);
    }
}
