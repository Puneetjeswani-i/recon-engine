package com.recon.common.events;

/** Kafka topic names, in one place so producer and consumer can't drift apart. */
public final class Topics {

    /** {@link PaymentEvent}s, keyed by paymentId. */
    public static final String PAYMENTS = "payments";

    /** Dead-letter topic: payment events that failed after all retries, parked for a human. */
    public static final String PAYMENTS_DLT = "payments.DLT";

    private Topics() {
    }
}
