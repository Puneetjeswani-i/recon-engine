package com.recon.common.events;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.time.Instant;
import java.util.UUID;

/**
 * Something that happened to a payment, published on the {@link Topics#PAYMENTS} topic, keyed by
 * {@link #paymentId()} so all events of one payment stay in order on one partition.
 *
 * <p>On the wire it's JSON with a {@code "type"} field naming the event, e.g.
 * <pre>{"type":"PaymentCaptured","eventId":"…","version":1,"paymentId":"pay_42",…,"amount":100000,"currency":"INR"}</pre>
 *
 * <p>Schema evolution rules (we have no schema registry, so these are on us):
 * <ul>
 *   <li>Adding an optional field is fine; consumers must ignore fields they don't know.</li>
 *   <li>Renaming, removing or changing the meaning of a field needs a new {@code version}, and consumers
 *       must handle every version still in flight.</li>
 * </ul>
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = PaymentCaptured.class, name = "PaymentCaptured"),
        @JsonSubTypes.Type(value = RefundProcessed.class, name = "RefundProcessed"),
        @JsonSubTypes.Type(value = ChargebackRaised.class, name = "ChargebackRaised")
})
public sealed interface PaymentEvent permits PaymentCaptured, RefundProcessed, ChargebackRaised {

    /** Unique per event, set by the producer. Consumers dedupe on it (at-least-once delivery → duplicates). */
    UUID eventId();

    /** Schema version of this event type, starting at 1. */
    int version();

    /** When it happened at the source (not when we received it). */
    Instant occurredAt();

    /** The Kafka message key. */
    String paymentId();

    String merchantId();

    /** Minor units (paise for INR), always positive. The event type says which way money moves. */
    long amount();

    /** ISO 4217, e.g. "INR". */
    String currency();
}
