package com.recon.ledger.domain;

/**
 * An account's totals and its balance read from its normal side (see {@link AccountType#balance}).
 * All amounts are minor units (paise).
 */
public record AccountBalance(Account account, long totalDebits, long totalCredits, long balance) {

    public static AccountBalance of(Account account, long totalDebits, long totalCredits) {
        return new AccountBalance(account, totalDebits, totalCredits, account.type().balance(totalDebits, totalCredits));
    }
}
