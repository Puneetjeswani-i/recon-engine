package com.recon.recon.settlement;

import java.util.List;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Inserts a chunk of lines in one batched statement, inside the chunk's transaction.
 * ON CONFLICT DO NOTHING: if a line is ever written twice (it shouldn't be), the second copy is ignored.
 */
@Component
public class SettlementLineWriter implements ItemWriter<SettlementLine> {

    private static final String SQL = """
            INSERT INTO settlement_lines (file_id, line_number, raw, settlement_date, utr, bank_ref, payment_id, merchant_id,
                                          txn_date, type, gross, fee, gst, net)
            VALUES (:fileId, :lineNumber, :raw, :settlementDate, :utr, :bankRef, :paymentId, :merchantId,
                    :txnDate, :type, :gross, :fee, :gst, :net)
            ON CONFLICT (file_id, line_number) DO NOTHING""";

    private final NamedParameterJdbcTemplate jdbc;

    public SettlementLineWriter(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void write(Chunk<? extends SettlementLine> chunk) {
        List<MapSqlParameterSource> rows = chunk.getItems().stream().map(l -> new MapSqlParameterSource()
                .addValue("fileId", l.fileId())
                .addValue("lineNumber", l.lineNumber())
                .addValue("raw", l.raw())
                .addValue("settlementDate", l.settlementDate())
                .addValue("utr", l.utr())
                .addValue("bankRef", l.bankRef())
                .addValue("paymentId", l.paymentId())
                .addValue("merchantId", l.merchantId())
                .addValue("txnDate", l.txnDate())
                .addValue("type", l.type())
                .addValue("gross", l.gross())
                .addValue("fee", l.fee())
                .addValue("gst", l.gst())
                .addValue("net", l.net())).toList();
        jdbc.batchUpdate(SQL, rows.toArray(MapSqlParameterSource[]::new));
    }
}
