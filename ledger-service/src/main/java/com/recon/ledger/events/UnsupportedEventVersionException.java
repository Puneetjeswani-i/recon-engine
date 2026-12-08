package com.recon.ledger.events;

/** The producer sent a schema version this consumer doesn't understand yet. */
public class UnsupportedEventVersionException extends RuntimeException {
    public UnsupportedEventVersionException(String type, int version) {
        super(type + " version " + version + " is not supported");
    }
}
