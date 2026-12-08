package com.recon.common.events;

/** Kafka topic names, in one place so producer and consumer can't drift apart. */
public final class Topics {

    /** Partitions of every topic: whoever creates a topic first must agree, or key → partition mapping breaks. */
    public static final int PARTITIONS = 3;

    /** {@link PaymentEvent}s, keyed by paymentId. */
    public static final String PAYMENTS = "payments";

    /** Dead-letter topic: payment events that failed after all retries, parked for a human. */
    public static final String PAYMENTS_DLT = "payments.DLT";

    /** {@link EntryPosted} events from the ledger's outbox, keyed by the reference's subject (e.g. the paymentId). */
    public static final String LEDGER_ENTRIES = "ledger.entries";

    private Topics() {
    }
}
