package com.recon.ledger.events;

/** No pricing for this merchant. Retrying won't help: the event needs a human (dead-letter topic). */
public class UnknownMerchantException extends RuntimeException {
    public UnknownMerchantException(String merchantId) {
        super("no pricing for merchant " + merchantId);
    }
}
