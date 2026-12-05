package com.recon.ledger.domain;

/** A row of the chart of accounts. Every posting to it must be in its currency. */
public record Account(long id, String code, String name, AccountType type, String currency) {
}
