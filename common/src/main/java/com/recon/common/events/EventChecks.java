package com.recon.common.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Shared validation for every {@link PaymentEvent}: a malformed event is rejected when it's built or parsed. */
final class EventChecks {

    private EventChecks() {
    }

    static void check(UUID eventId, int version, Instant occurredAt, String paymentId, String merchantId,
                      long amount, String currency) {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        requireText(paymentId, "paymentId");
        requireText(merchantId, "merchantId");
        if (version < 1) {
            throw new IllegalArgumentException("version must be >= 1, was " + version);
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive, was " + amount);
        }
        if (currency == null || !currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("currency must be 3 upper-case letters, was " + currency);
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
