package com.recon.recon.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.batch.core.BatchStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@Testcontainers
class SettlementImportTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    SettlementImporter importer;

    @Autowired
    JdbcClient jdbc;

    @TempDir
    Path dir;

    @Test
    void importsEveryLineRawAndNormalized() throws Exception {
        var lines = SettlementFiles.validLines(2_500, 1);   // 3 chunks: 1000 + 1000 + 500
        var result = importer.importFile(SettlementFiles.write(dir, "hdfc-1.csv", lines));

        assertThat(result.status()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(result.imported()).isEqualTo(2_500);
        assertThat(result.rejected()).isZero();
        assertThat(jdbc.sql("SELECT raw FROM settlement_lines WHERE file_id = :f AND line_number = 2")
                .param("f", result.fileId()).query(String.class).single()).isEqualTo(lines.getFirst());
        assertThat(jdbc.sql("SELECT status FROM settlement_files WHERE id = :f")
                .param("f", result.fileId()).query(String.class).single()).isEqualTo("COMPLETED");
    }

    @Test
    void badLinesAreRejectedWithTheirReasonAndTheRestIsImported() throws Exception {
        List<String> lines = new ArrayList<>(SettlementFiles.validLines(2_000, 2));
        lines.set(9, "garbage");                                                     // file line 11
        lines.set(1_499, lines.get(1_499).replace(",SALE,", ",PAYOUT,"));            // file line 1501

        var result = importer.importFile(SettlementFiles.write(dir, "hdfc-2.csv", lines));

        assertThat(result.status()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(result.imported()).isEqualTo(1_998);
        assertThat(result.rejected()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT line_number || ': ' || reason FROM settlement_rejects WHERE file_id = :f ORDER BY line_number")
                .param("f", result.fileId()).query(String.class).list())
                .containsExactly("11: expected 9 columns, found 1", "1501: unknown type 'PAYOUT'");
    }

    @Test
    void tooManyBadLinesFailTheFile() throws Exception {
        List<String> lines = new ArrayList<>(SettlementFiles.validLines(1_000, 3));
        for (int i = 0; i < 11; i++) {          // limit for 1,000 lines is max(10, 1%) = 10
            lines.set(i * 50, "broken," + i);
        }
        var result = importer.importFile(SettlementFiles.write(dir, "hdfc-3.csv", lines));

        assertThat(result.status()).isEqualTo(BatchStatus.FAILED);
        assertThat(result.rejected()).isEqualTo(11);
        assertThat(jdbc.sql("SELECT status FROM settlement_files WHERE id = :f")
                .param("f", result.fileId()).query(String.class).single()).isEqualTo("FAILED");
    }

    @Test
    void theSameFileCannotBeImportedTwice() throws Exception {
        var lines = SettlementFiles.validLines(100, 4);
        var first = importer.importFile(SettlementFiles.write(dir, "hdfc-4.csv", lines));

        assertThatThrownBy(() -> importer.importFile(SettlementFiles.write(dir, "hdfc-4-again.csv", lines)))
                .isInstanceOf(DuplicateSettlementFileException.class)
                .hasMessageContaining("settlement file " + first.fileId());
        assertThat(jdbc.sql("SELECT count(*) FROM settlement_lines WHERE file_id = :f")
                .param("f", first.fileId()).query(Long.class).single()).isEqualTo(100);
    }

    @Test
    void anUnknownHeaderIsRefusedBeforeAnythingIsImported() throws Exception {
        Path file = dir.resolve("icici.csv");
        java.nio.file.Files.write(file, List.of("date,ref,amount", "09-12-2026,X,1.00"));
        long filesBefore = jdbc.sql("SELECT count(*) FROM settlement_files").query(Long.class).single();

        assertThatThrownBy(() -> importer.importFile(file)).isInstanceOf(UnsupportedSettlementFileException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM settlement_files").query(Long.class).single()).isEqualTo(filesBefore);
    }
}
