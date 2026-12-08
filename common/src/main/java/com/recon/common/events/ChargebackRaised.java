package com.recon.common.events;

import java.time.Instant;
import java.util.UUID;

/** The customer's bank pulled money back (a dispute). */
public record ChargebackRaised(
        UUID eventId,
        int version,
        Instant occurredAt,
        String paymentId,
        String merchantId,
        long amount,
        String currency) implements PaymentEvent {

    public ChargebackRaised {
        EventChecks.check(eventId, version, occurredAt, paymentId, merchantId, amount, currency);
    }
}
