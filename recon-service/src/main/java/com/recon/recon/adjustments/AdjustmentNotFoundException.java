package com.recon.recon.adjustments;

public class AdjustmentNotFoundException extends RuntimeException {
    public AdjustmentNotFoundException(long id) {
        super("adjustment " + id + " not found");
    }
}
