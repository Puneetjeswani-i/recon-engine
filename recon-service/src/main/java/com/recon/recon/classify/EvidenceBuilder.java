package com.recon.recon.classify;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Gathers the {@link Evidence} for a break from recon's own tables. Read-only. */
@Service
public class EvidenceBuilder {

    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    private final JdbcClient jdbc;
    private final BankFeeSchedule fees;

    public EvidenceBuilder(JdbcClient jdbc, BankFeeSchedule fees) {
        this.jdbc = jdbc;
        this.fees = fees;
    }

    private record BreakRow(long id, String kind, Long entryId, Long lineId, String paymentId, String type, long amount,
                            LocalDate txnDate) {
    }

    public Evidence forBreak(long breakId) {
        BreakRow b = jdbc.sql("""
                        SELECT id, kind, entry_id, settlement_line_id, payment_id, type, amount, txn_date
                        FROM breaks WHERE id = :id""")
                .param("id", breakId)
                .query((rs, n) -> new BreakRow(rs.getLong(1), rs.getString(2), (Long) rs.getObject(3),
                        (Long) rs.getObject(4), rs.getString(5), rs.getString(6), rs.getLong(7),
                        rs.getObject(8, LocalDate.class)))
                .optional()
                .orElseThrow(() -> new com.recon.recon.breaks.BreakNotFoundException(breakId));

        Long other = otherSideAmount(b);
        boolean feeGap = false;
        if (other != null) {
            long ours = b.kind().equals("UNMATCHED_BANK") ? other : b.amount();
            long bank = b.kind().equals("UNMATCHED_BANK") ? b.amount() : other;
            feeGap = fees.gapIsTheFee(ours, bank, b.type());
        }

        LocalTime postedAt = b.entryId() == null ? null
                : jdbc.sql("SELECT received_at FROM ledger_txns WHERE entry_id = :e").param("e", b.entryId())
                        .query(OffsetDateTime.class).optional()
                        .map(t -> t.atZoneSameInstant(INDIA).toLocalTime().withSecond(0).withNano(0)).orElse(null);
        boolean afterCutoff = postedAt != null && !postedAt.isBefore(fees.cutoff());

        boolean nextDayIn = jdbc.sql("SELECT EXISTS (SELECT 1 FROM settlement_lines WHERE txn_date > :d)")
                .param("d", b.txnDate()).query(Boolean.class).single();

        return new Evidence(b.id(), b.kind(), b.type(), b.amount(), b.paymentId(), b.txnDate(), other, feeGap,
                postedAt, afterCutoff, nextDayIn);
    }

    /**
     * For a one-sided break: the amount of an UNMATCHED line on the other side for the same payment and type
     * within a day, i.e. "it's there, but for a different amount". Null if the other side has nothing.
     */
    private Long otherSideAmount(BreakRow b) {
        if (b.paymentId() == null || b.kind().equals("DUPLICATE")) {
            return null;
        }
        if (b.kind().equals("UNMATCHED_INTERNAL")) {
            return jdbc.sql("""
                            SELECT gross FROM settlement_lines
                            WHERE payment_id = :p AND type = :t AND gross <> :a
                              AND txn_date BETWEEN CAST(:d AS date) - 1 AND CAST(:d AS date) + 1
                            ORDER BY id LIMIT 1""")
                    .param("p", b.paymentId()).param("t", b.type()).param("a", b.amount()).param("d", b.txnDate())
                    .query(Long.class).optional().orElse(null);
        }
        return jdbc.sql("""
                        SELECT amount FROM ledger_txns
                        WHERE payment_id = :p AND kind = :k AND amount <> :a
                          AND txn_date BETWEEN CAST(:d AS date) - 1 AND CAST(:d AS date) + 1
                        ORDER BY entry_id LIMIT 1""")
                .param("p", b.paymentId()).param("k", b.type().equals("SALE") ? "CAPTURE" : b.type())
                .param("a", b.amount()).param("d", b.txnDate())
                .query(Long.class).optional().orElse(null);
    }
}
