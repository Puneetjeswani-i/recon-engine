package com.recon.ledger.events;

/** A refund or chargeback would give back more than was captured for the payment (or nothing was captured). */
public class ExceedsCapturedAmountException extends RuntimeException {
    public ExceedsCapturedAmountException(String message) {
        super(message);
    }
}
