package com.recon.recon.matching;

import java.time.LocalDate;

/** What the BANK says: one settlement line, normalized (paymentId, type, gross in paise). */
public record BankLine(long lineId, String paymentId, String type, long gross, LocalDate txnDate) {
}
