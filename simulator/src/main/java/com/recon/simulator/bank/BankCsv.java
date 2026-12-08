package com.recon.simulator.bank;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Writes the settlement file. Dates are dd-MM-yyyy (how Indian banks write them, not ISO like us),
 * amounts are rupees with 2 decimals, always positive: the type column says which way money moved.
 */
public final class BankCsv {

    public static final String HEADER = "settlement_date,utr,bank_ref,txn_date,type,gross,fee,gst,net";
    static final DateTimeFormatter BANK_DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    private BankCsv() {
    }

    public static String write(List<BankRow> rows) {
        StringBuilder csv = new StringBuilder(HEADER).append('\n');
        for (BankRow r : rows) {
            csv.append(r.settlementDate().format(BANK_DATE)).append(',')
                    .append(r.utr()).append(',')
                    .append(r.bankRef()).append(',')
                    .append(r.txnDate().format(BANK_DATE)).append(',')
                    .append(r.type()).append(',')
                    .append(BankConventions.rupees(r.gross())).append(',')
                    .append(BankConventions.rupees(r.fee())).append(',')
                    .append(BankConventions.rupees(r.gst())).append(',')
                    .append(BankConventions.rupees(r.net())).append('\n');
        }
        return csv.toString();
    }
}
