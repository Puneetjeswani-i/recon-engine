package com.recon.recon.matching;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Component;

/**
 * M12: writes a run's results with Postgres COPY: one stream of CSV instead of 2 million INSERTs. Before: 73 s with
 * plain batched INSERTs, ~28 s with reWriteBatchedInserts.
 *
 * <p>It borrows the CURRENT transaction's connection ({@link DataSourceUtils}), so the rows commit or roll back with
 * the rest of the run, exactly like the INSERTs did.
 *
 * <p>CSV rules: an unquoted empty field is NULL; every text value is quoted, with {@code "} doubled, so an empty string,
 * a comma or a quote inside a payment id can't be mistaken for NULL or a new column.
 */
@Component
class MatchResultCopier {

    static final String COPY = """
            COPY match_results (run_id, outcome, rule, confidence, entry_id, settlement_line_id, payment_id, type, amount)
            FROM STDIN WITH (FORMAT csv)""";

    private final DataSource dataSource;

    MatchResultCopier(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    long copy(List<MapSqlParameterSource> rows) {
        StringBuilder csv = new StringBuilder(rows.size() * 80);
        for (MapSqlParameterSource r : rows) {
            csv.append(r.getValue("run")).append(',')
                    .append(text(r.getValue("outcome"))).append(',')
                    .append(text(r.getValue("rule"))).append(',')
                    .append(number(r.getValue("confidence"))).append(',')
                    .append(number(r.getValue("entry"))).append(',')
                    .append(number(r.getValue("line"))).append(',')
                    .append(text(r.getValue("payment"))).append(',')
                    .append(text(r.getValue("type"))).append(',')
                    .append(r.getValue("amount")).append('\n');
        }
        Connection c = DataSourceUtils.getConnection(dataSource);      // the run's own transaction
        try (Reader in = new StringReader(csv.toString())) {
            return c.unwrap(PGConnection.class).getCopyAPI().copyIn(COPY, in);
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("COPY of " + rows.size() + " match results failed", e);
        } finally {
            DataSourceUtils.releaseConnection(c, dataSource);
        }
    }

    static String text(Object v) {
        return v == null ? "" : "\"" + v.toString().replace("\"", "\"\"") + "\"";
    }

    static String number(Object v) {
        return v == null ? "" : v.toString();
    }
}
