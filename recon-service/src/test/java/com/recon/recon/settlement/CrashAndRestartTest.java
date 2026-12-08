package com.recon.recon.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.batch.core.BatchStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * M5 "Done when": a 100k-line file imports; a forced crash + restart produces identical results.
 */
@SpringBootTest
@Testcontainers
class CrashAndRestartTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final int LINES = 100_000;
    static final int CRASH_ON_CHUNK = 43;   // dies while writing lines 42,001–43,000

    @Autowired
    SettlementImporter importer;

    @Autowired
    JdbcClient jdbc;

    /** The real writer, but it blows up once, mid-file, like a crash or a DB outage would. */
    @MockitoSpyBean
    SettlementLineWriter writer;

    @TempDir
    Path dir;

    @Test
    void crashHalfwayThenRestartGivesExactlyTheSameResultAsACleanImport() throws Exception {
        List<String> lines = SettlementFiles.validLines(LINES, 2026);

        // A clean, crash-free import of the same lines: the reference the crashed one must equal.
        var clean = importer.importFile(SettlementFiles.write(dir, "reference.csv", lines.subList(0, LINES)));
        assertThat(clean.status()).isEqualTo(BatchStatus.COMPLETED);

        // The file under test: the same lines plus one more at the end, so its hash differs from the
        // reference (otherwise it would be refused as a duplicate file).
        List<String> withOneMore = new java.util.ArrayList<>(lines);
        withOneMore.add(SettlementFiles.validLines(1, 9).getFirst());
        Path file = SettlementFiles.write(dir, "hdfc-big.csv", withOneMore);

        AtomicInteger chunks = new AtomicInteger();
        doAnswer(call -> {
            if (chunks.incrementAndGet() == CRASH_ON_CHUNK) {
                throw new IllegalStateException("simulated crash in chunk " + CRASH_ON_CHUNK);
            }
            return call.callRealMethod();
        }).when(writer).write(any());

        long start = System.nanoTime();
        var crashed = importer.importFile(file);
        assertThat(crashed.status()).isEqualTo(BatchStatus.FAILED);
        assertThat(crashed.imported()).as("the 42 committed chunks survive the crash").isEqualTo(42_000);

        var restarted = importer.importFile(file);     // same file → same job instance → restart
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertThat(restarted.fileId()).isEqualTo(crashed.fileId());
        assertThat(restarted.status()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(restarted.imported()).isEqualTo(LINES + 1);
        assertThat(restarted.rejected()).isZero();

        // Identical to the clean import, line by line (the extra last line aside).
        assertThat(normalized(restarted.fileId(), LINES + 1)).isEqualTo(normalized(clean.fileId(), LINES + 1));

        // The restart really resumed: it read only what was left, it did not start over.
        long readOnRestart = jdbc.sql("""
                        SELECT s.read_count FROM batch_step_execution s
                        JOIN batch_job_execution j ON j.job_execution_id = s.job_execution_id
                        JOIN batch_job_execution_params p ON p.job_execution_id = j.job_execution_id
                        WHERE p.parameter_name = 'fileId' AND p.parameter_value = :f
                        ORDER BY s.step_execution_id DESC LIMIT 1""")
                .param("f", Long.toString(restarted.fileId())).query(Long.class).single();
        assertThat(readOnRestart).isEqualTo(LINES + 1 - 42_000);

        System.out.printf("100,001 lines: crashed after 42,000, restarted, finished. %d ms in total%n", millis);
    }

    /** Every normalized column except the file id, for lines below {@code upTo}. */
    private List<String> normalized(long fileId, int upTo) {
        return jdbc.sql("""
                        SELECT concat_ws('|', line_number, raw, settlement_date, utr, bank_ref, payment_id, txn_date,
                                         type, gross, fee, gst, net)
                        FROM settlement_lines WHERE file_id = :f AND line_number <= :n ORDER BY line_number""")
                .param("f", fileId).param("n", upTo)
                .query(String.class).list();
    }
}
