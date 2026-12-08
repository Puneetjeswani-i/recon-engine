package com.recon.recon.settlement;

/** The exact same file (same SHA-256) was already imported. */
public class DuplicateSettlementFileException extends RuntimeException {
    public DuplicateSettlementFileException(String fileName, long existingFileId) {
        super(fileName + " was already imported as settlement file " + existingFileId);
    }
}
