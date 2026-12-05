package com.recon.ledger.domain;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One line of a journal entry: "debit (or credit) account X by N paise in currency C".
 * Validates only what can be checked on a single line. Whether the whole entry balances is
 * {@link JournalEntry}'s job.
 *
 * @param amount minor units (paise for INR), always > 0. The direction says which side it is on.
 */
public record Posting(long accountId, Direction direction, long amount, String currency) {

    private static final Pattern ISO_CURRENCY = Pattern.compile("[A-Z]{3}");

    public Posting {
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(currency, "currency");
        if (accountId <= 0) {
            throw new IllegalArgumentException("accountId must be positive, was " + accountId);
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be > 0 paise, was " + amount);
        }
        if (!ISO_CURRENCY.matcher(currency).matches()) {
            throw new IllegalArgumentException("currency must be a 3-letter ISO code like INR, was '" + currency + "'");
        }
    }

    public static Posting debit(long accountId, long amount, String currency) {
        return new Posting(accountId, Direction.DEBIT, amount, currency);
    }

    public static Posting credit(long accountId, long amount, String currency) {
        return new Posting(accountId, Direction.CREDIT, amount, currency);
    }
}
