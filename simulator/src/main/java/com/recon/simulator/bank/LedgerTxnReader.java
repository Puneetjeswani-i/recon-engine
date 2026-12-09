package com.recon.simulator.bank;

import com.recon.banksim.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads what the ledger posted against {@code bank_settlement_clearing} between two dates (inclusive):
 * captures (the bank owes us), refunds and chargebacks (money going back out).
 */
public final class LedgerTxnReader {

    /** Business dates are Indian dates: a payment at 01:00 IST on the 9th is the 9th, even though UTC says the 8th. */
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private LedgerTxnReader() {
    }

    public static List<LedgerTxn> read(Connection db, LocalDate from, LocalDate to) throws SQLException {
        String sql = """
                SELECT e.reference, e.created_at, p.amount,
                       (SELECT a2.code FROM postings p2 JOIN accounts a2 ON a2.id = p2.account_id
                        WHERE p2.entry_id = e.id AND a2.code LIKE 'merchant_payable:%' LIMIT 1) AS merchant_account
                FROM journal_entries e
                JOIN postings p ON p.entry_id = e.id
                JOIN accounts a ON a.id = p.account_id
                WHERE a.code = 'bank_settlement_clearing'
                  AND (e.reference LIKE 'capture:%' OR e.reference LIKE 'refund:%' OR e.reference LIKE 'chargeback:%')
                  AND e.reverses_entry_id IS NULL
                  AND e.created_at >= ? AND e.created_at < ?
                ORDER BY e.id""";
        List<LedgerTxn> txns = new ArrayList<>();
        try (var s = db.prepareStatement(sql)) {
            s.setTimestamp(1, Timestamp.from(from.atStartOfDay(IST).toInstant()));
            s.setTimestamp(2, Timestamp.from(to.plusDays(1).atStartOfDay(IST).toInstant()));
            try (var rs = s.executeQuery()) {
                while (rs.next()) {
                    String reference = rs.getString(1);
                    int colon = reference.indexOf(':');
                    var kind = LedgerTxn.Kind.valueOf(reference.substring(0, colon).toUpperCase());
                    LocalDate date = rs.getTimestamp(2).toInstant().atZone(IST).toLocalDate();
                    String account = rs.getString(4);                 // merchant_payable:<merchant>:<currency>
                    String merchant = account == null ? null : account.split(":")[1];
                    txns.add(new LedgerTxn(kind, reference.substring(colon + 1), rs.getLong(3), date, merchant));
                }
            }
        }
        return txns;
    }
}
