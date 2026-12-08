package com.recon.common.events;

import java.time.Instant;
import java.util.UUID;

/** A customer's payment was captured: money is on its way to us from the bank. */
public record PaymentCaptured(
        UUID eventId,
        int version,
        Instant occurredAt,
        String paymentId,
        String merchantId,
        long amount,
        String currency) implements PaymentEvent {

    public PaymentCaptured {
        EventChecks.check(eventId, version, occurredAt, paymentId, merchantId, amount, currency);
    }
}
