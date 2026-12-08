package com.recon.recon.settlement;

/** Not a format we can read (e.g. the header changed): nothing is imported. */
public class UnsupportedSettlementFileException extends RuntimeException {
    public UnsupportedSettlementFileException(String message) {
        super(message);
    }
}
