package com.recon.recon.settlement;

import java.time.LocalDate;

/** A parsed, normalized settlement line. Amounts in paise; {@code raw} kept as the bank sent it. */
public record SettlementLine(
        long fileId,
        int lineNumber,
        String raw,
        LocalDate settlementDate,
        String utr,
        String bankRef,
        String paymentId,
        LocalDate txnDate,
        String type,
        long gross,
        long fee,
        long gst,
        long net) {
}
