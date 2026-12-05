package com.recon.ledger.domain;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One business event (capture, fee, payout, reversal...) made of two or more postings.
 * Immutable: once built it cannot change, and it can only be built if it balances.
 *
 * @param reference        business id this entry is about (e.g. "pay_abc123"), may be null
 * @param reversesEntryId  id of the entry this one cancels, or null if it is not a reversal
 */
public record JournalEntry(String description, String reference, Long reversesEntryId, List<Posting> postings) {

    public JournalEntry {
        Objects.requireNonNull(description, "description");
        if (description.isBlank()) {
            throw new IllegalArgumentException("description must not be blank");
        }
        Objects.requireNonNull(postings, "postings");
        postings = List.copyOf(postings); // defensive copy: nobody can add a posting after validation
        requireBalanced(postings);
    }

    public static JournalEntry of(String description, String reference, List<Posting> postings) {
        return new JournalEntry(description, reference, null, postings);
    }

    /**
     * ✍️ M1 STEP 3: YOURS TO WRITE.
     *
     * <p>The double-entry rule. Throw {@link UnbalancedEntryException} (with a message a human can debug)
     * unless BOTH are true:
     * <ol>
     *   <li>the entry has at least 2 postings</li>
     *   <li>for EVERY currency in the entry: sum of DEBIT amounts == sum of CREDIT amounts</li>
     * </ol>
     *
     * <p>The tests in {@code JournalEntryTest} are the spec. Read them first; one of them is sneaky.
     */
    static void requireBalanced(List<Posting> postings) {
        if (postings.size() < 2) {
            throw new UnbalancedEntryException("Less Postings");
        }
        Map<String, Long> totals = new HashMap<>(); // the notebook: currency -> running total

        for (Posting p : postings) {
            long current = totals.getOrDefault(p.currency(), 0L);

            if (p.direction() == Direction.DEBIT) {
                current = current + p.amount();
            } else {
                current = current - p.amount();
            }

            totals.put(p.currency(), current);
        }

        for (var line : totals.entrySet()) {
            if (line.getValue() != 0L) {
                throw new UnbalancedEntryException(line.getKey() + " unbalanced by " + line.getValue());
            }
        }
        // TODO piece 4: Math.addExact / Math.subtractExact for the overflow test
    }
}
