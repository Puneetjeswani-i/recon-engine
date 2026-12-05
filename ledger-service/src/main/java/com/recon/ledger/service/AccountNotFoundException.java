package com.recon.ledger.service;

public class AccountNotFoundException extends RuntimeException {

    public AccountNotFoundException(Object accountIds) {
        super("account(s) not found: " + accountIds);
    }
}
