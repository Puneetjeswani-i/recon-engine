package com.recon.recon.matching;

import java.time.LocalDate;

/** What WE booked, in the bank's vocabulary: type is SALE / REFUND / CHARGEBACK, amount is gross in paise. */
public record InternalTxn(long entryId, String paymentId, String type, long amount, LocalDate txnDate, String merchantId) {

    public InternalTxn(long entryId, String paymentId, String type, long amount, LocalDate txnDate) {
        this(entryId, paymentId, type, amount, txnDate, null);
    }
}
