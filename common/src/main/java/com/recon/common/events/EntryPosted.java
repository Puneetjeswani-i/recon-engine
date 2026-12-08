package com.recon.common.events;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Published by the ledger (through its outbox) on {@link Topics#LEDGER_ENTRIES} after a journal entry commits.
 * recon-service reads it to know what the books say.
 *
 * <p>Delivery is at-least-once: consumers must dedupe on {@link #eventId()}.
 *
 * @param reference        e.g. {@code capture:pay_42}; may be null for manual entries
 * @param reversesEntryId  set when this entry cancels an earlier one
 */
public record EntryPosted(
        UUID eventId,
        int version,
        Instant occurredAt,
        long entryId,
        String description,
        String reference,
        Long reversesEntryId,
        List<Line> postings) {

    /** One posting, named by account code so consumers don't need the ledger's internal ids. */
    public record Line(String accountCode, String direction, long amount, String currency) {
    }

    public EntryPosted {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (version < 1) {
            throw new IllegalArgumentException("version must be >= 1, was " + version);
        }
        if (postings == null || postings.size() < 2) {
            throw new IllegalArgumentException("an entry has at least 2 postings");
        }
        postings = List.copyOf(postings);
    }
}
