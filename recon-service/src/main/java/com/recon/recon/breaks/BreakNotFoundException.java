package com.recon.recon.breaks;

public class BreakNotFoundException extends RuntimeException {
    public BreakNotFoundException(long id) {
        super("break " + id + " not found");
    }
}
