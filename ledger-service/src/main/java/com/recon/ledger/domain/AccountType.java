package com.recon.ledger.domain;

/**
 * What an account represents, which decides how its balance is read.
 *
 * <pre>
 *   "List A": what we HAVE / SPENT   ASSET, EXPENSE                 balance = debits  - credits
 *   "List B": what we OWE / EARNED   LIABILITY, EQUITY, REVENUE     balance = credits - debits
 * </pre>
 */
public enum AccountType {
    ASSET(Direction.DEBIT),
    EXPENSE(Direction.DEBIT),
    LIABILITY(Direction.CREDIT),
    EQUITY(Direction.CREDIT),
    REVENUE(Direction.CREDIT);

    private final Direction normalBalance;

    AccountType(Direction normalBalance) {
        this.normalBalance = normalBalance;
    }

    /** The side on which this account normally grows. */
    public Direction normalBalance() {
        return normalBalance;
    }

    /**
     * Balance in minor units (paise), read from this account's normal side.
     * Positive means "the normal state" (e.g. we have money, or we owe money).
     *
     * @throws ArithmeticException if the result does not fit in a long (never silently wraps)
     */
    public long balance(long totalDebits, long totalCredits) {
        return normalBalance == Direction.DEBIT
                ? Math.subtractExact(totalDebits, totalCredits)
                : Math.subtractExact(totalCredits, totalDebits);
    }
}
