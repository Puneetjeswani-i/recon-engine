package com.recon.ledger.domain;

import java.time.OffsetDateTime;

/** One line of an account's statement: a posting plus the entry it belongs to. */
public record AccountPosting(
        long postingId,
        long entryId,
        String description,
        String reference,
        Direction direction,
        long amount,
        String currency,
        OffsetDateTime createdAt) {
}
