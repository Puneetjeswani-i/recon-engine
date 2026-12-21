package com.recon.ledger.outbox;

import java.util.UUID;

public record OutboxMessage(long id, UUID eventId, String topic, String key, String payload, String traceparent) {
}
