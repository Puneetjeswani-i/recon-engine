package com.recon.banksim;

import java.time.LocalDate;

/** One money movement the ledger posted against the bank: what the bank's file should report. */
public record LedgerTxn(Kind kind, String paymentId, long amount, LocalDate txnDate, String merchantId) {

    /** Merchant unknown: the bank can't aggregate it, it's always itemized. */
    public LedgerTxn(Kind kind, String paymentId, long amount, LocalDate txnDate) {
        this(kind, paymentId, amount, txnDate, null);
    }

    public enum Kind {
        CAPTURE("SALE"), REFUND("REFUND"), CHARGEBACK("CHARGEBACK");

        /** How the bank names it in the file. */
        public final String bankType;

        Kind(String bankType) {
            this.bankType = bankType;
        }
    }
}
