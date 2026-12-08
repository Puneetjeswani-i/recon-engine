package com.recon.common.events;

import java.time.Instant;
import java.util.UUID;

/** We refunded (part of) a captured payment to the customer. */
public record RefundProcessed(
        UUID eventId,
        int version,
        Instant occurredAt,
        String paymentId,
        String merchantId,
        long amount,
        String currency) implements PaymentEvent {

    public RefundProcessed {
        EventChecks.check(eventId, version, occurredAt, paymentId, merchantId, amount, currency);
    }
}
