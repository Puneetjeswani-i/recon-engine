package com.recon.recon.breaks;

/** The action doesn't fit the break's current state, e.g. assigning a resolved break. */
public class BreakConflictException extends RuntimeException {
    public BreakConflictException(String message) {
        super(message);
    }
}
