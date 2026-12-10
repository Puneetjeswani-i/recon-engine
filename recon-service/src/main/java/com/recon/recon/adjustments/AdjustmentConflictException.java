package com.recon.recon.adjustments;

/** The adjustment (or its break) is not in a state that allows this. */
public class AdjustmentConflictException extends RuntimeException {
    public AdjustmentConflictException(String message) {
        super(message);
    }
}
