package com.recon.ledger.events;

/** Fee + GST would be more than the payment itself, so the merchant would owe us money for being paid. */
public class InvalidPricingException extends RuntimeException {
    public InvalidPricingException(String message) {
        super(message);
    }
}
