package com.recon.recon.settlement;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Imports one settlement file:
 * <ol>
 *   <li>check the header and fingerprint the file (SHA-256, line count) without parsing a single line;</li>
 *   <li>same hash already COMPLETED → refuse; same hash IMPORTING/FAILED → this is a RESTART of that run;</li>
 *   <li>run the batch job (synchronously) and record the outcome.</li>
 * </ol>
 * More than max(10, 1% of the lines) rejected → the file is marked FAILED: the format probably changed.
 */
@Service
public class SettlementImporter {

    private final JobOperator jobOperator;
    private final Job job;
    private final JdbcClient jdbc;

    public SettlementImporter(JobOperator jobOperator, Job settlementImportJob, JdbcClient jdbc) {
        this.jobOperator = jobOperator;
        this.job = settlementImportJob;
        this.jdbc = jdbc;
    }

    public record ImportResult(long fileId, BatchStatus status, long imported, long rejected) {
    }

    public ImportResult importFile(Path file) throws Exception {
        return importFile(file, file.getFileName().toString());
    }

    /** @param fileName the name to record (an upload is stored under a generated name) */
    public ImportResult importFile(Path file, String fileName) throws Exception {
        Fingerprint print = fingerprint(file);
        long fileId = registerOrResume(fileName, print);

        var params = new JobParametersBuilder()
                .addLong("fileId", fileId)                          // identifies the run: same file → same run
                .addString("path", file.toAbsolutePath().toString(), false)
                .toJobParameters();
        JobExecution execution = jobOperator.start(job, params);   // a FAILED run with these params is RESTARTED

        long imported = count("SELECT count(*) FROM settlement_lines WHERE file_id = :f", fileId);
        long rejected = count("SELECT count(*) FROM settlement_rejects WHERE file_id = :f", fileId);
        BatchStatus status = execution.getStatus();
        if (status == BatchStatus.COMPLETED && rejected > maxRejects(print.dataLines())) {
            status = BatchStatus.FAILED;   // too many bad lines to trust this file
        }
        jdbc.sql("""
                        UPDATE settlement_files SET status = :s, imported = :i, rejected = :r, finished_at = now()
                        WHERE id = :f""")
                .param("s", status == BatchStatus.COMPLETED ? "COMPLETED" : "FAILED")
                .param("i", imported).param("r", rejected).param("f", fileId)
                .update();
        return new ImportResult(fileId, status, imported, rejected);
    }

    static long maxRejects(int dataLines) {
        return Math.max(10, dataLines / 100);
    }

    private long registerOrResume(String fileName, Fingerprint print) {
        Optional<Object[]> existing = jdbc.sql("SELECT id, status FROM settlement_files WHERE sha256 = :h")
                .param("h", print.sha256())
                .query((rs, n) -> new Object[] {rs.getLong(1), rs.getString(2)})
                .optional();
        if (existing.isPresent()) {
            long id = (long) existing.get()[0];
            if ("COMPLETED".equals(existing.get()[1])) {
                throw new DuplicateSettlementFileException(fileName, id);
            }
            jdbc.sql("UPDATE settlement_files SET status = 'IMPORTING' WHERE id = :id").param("id", id).update();
            return id;
        }
        return jdbc.sql("""
                        INSERT INTO settlement_files (file_name, sha256, data_lines, status)
                        VALUES (:name, :hash, :lines, 'IMPORTING') RETURNING id""")
                .param("name", fileName)
                .param("hash", print.sha256())
                .param("lines", print.dataLines())
                .query(Long.class)
                .single();
    }

    record Fingerprint(String sha256, int dataLines) {
    }

    /** Hashes the bytes and counts lines in one pass; checks the header. */
    static Fingerprint fingerprint(Path file) throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        int lines = 0;
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), sha);
             var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String header = reader.readLine();
            if (!HdfcLineParser.HEADER.equals(header)) {
                throw new UnsupportedSettlementFileException("unexpected header: " + header);
            }
            while (reader.readLine() != null) {
                lines++;
            }
        }
        return new Fingerprint(HexFormat.of().formatHex(sha.digest()), lines);
    }

    private long count(String sql, long fileId) {
        return jdbc.sql(sql).param("f", fileId).query(Long.class).single();
    }
}
