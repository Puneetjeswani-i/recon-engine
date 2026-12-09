package com.recon.recon.matching;

import java.time.LocalDate;

/**
 * What the BANK says: one settlement line, normalized (paymentId, type, gross in paise). paymentId is null when the
 * bank didn't use our reference; merchantId is set on an AGGREGATED line (one line for many payments).
 */
public record BankLine(long lineId, String paymentId, String type, long gross, LocalDate txnDate, String merchantId) {

    public BankLine(long lineId, String paymentId, String type, long gross, LocalDate txnDate) {
        this(lineId, paymentId, type, gross, txnDate, null);
    }
}
