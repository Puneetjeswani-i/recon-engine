package com.recon.simulator.bank;

import java.time.LocalDate;

/** One line of the bank's settlement file. Amounts in paise here; the CSV writes them as rupees. */
public record BankRow(
        LocalDate settlementDate,
        String utr,
        String bankRef,
        LocalDate txnDate,
        String type,
        long gross,
        long fee,
        long gst,
        long net) {
}
