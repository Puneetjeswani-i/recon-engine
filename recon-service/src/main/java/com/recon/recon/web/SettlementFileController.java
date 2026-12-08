package com.recon.recon.web;

import com.recon.recon.settlement.SettlementImporter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * <pre>
 *   POST /settlement-files              multipart "file" → import it, return the outcome
 *   GET  /settlement-files/{id}         status and counts
 *   GET  /settlement-files/{id}/rejects the lines that couldn't be read, with reasons
 * </pre>
 */
@RestController
@RequestMapping("/settlement-files")
public class SettlementFileController {

    private final SettlementImporter importer;
    private final JdbcClient jdbc;
    private final Path storage;

    public SettlementFileController(SettlementImporter importer, JdbcClient jdbc,
                                    @Value("${recon.settlement.storage-dir}") Path storage) {
        this.importer = importer;
        this.jdbc = jdbc;
        this.storage = storage;
    }

    public record FileSummary(long id, String fileName, String sha256, int dataLines, String status,
                              Integer imported, Integer rejected) {
    }

    public record Reject(int lineNumber, String raw, String reason) {
    }

    /**
     * The upload is saved to disk first (not imported from memory): if the import crashes, the same bytes
     * are there for the restart. 201 even when the import FAILED: the file was received and recorded;
     * the body says what happened to it.
     */
    @PostMapping
    ResponseEntity<FileSummary> upload(@RequestParam("file") MultipartFile upload) throws Exception {
        if (upload.isEmpty()) {
            throw new IllegalArgumentException("the uploaded file is empty");
        }
        String name = safeName(upload.getOriginalFilename());
        Files.createDirectories(storage);
        Path saved = storage.resolve(UUID.randomUUID() + "-" + name);
        try (InputStream in = upload.getInputStream()) {
            Files.copy(in, saved);
        }
        var result = importer.importFile(saved, name);
        return ResponseEntity.status(HttpStatus.CREATED).body(find(result.fileId()));
    }

    @GetMapping("/{id}")
    FileSummary get(@PathVariable long id) {
        return find(id);
    }

    @GetMapping("/{id}/rejects")
    List<Reject> rejects(@PathVariable long id) {
        find(id);
        return jdbc.sql("SELECT line_number, raw, reason FROM settlement_rejects WHERE file_id = :id ORDER BY line_number")
                .param("id", id)
                .query((rs, n) -> new Reject(rs.getInt(1), rs.getString(2), rs.getString(3)))
                .list();
    }

    private FileSummary find(long id) {
        return jdbc.sql("""
                        SELECT id, file_name, sha256, data_lines, status, imported, rejected
                        FROM settlement_files WHERE id = :id""")
                .param("id", id)
                .query((rs, n) -> new FileSummary(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getString(5), (Integer) rs.getObject(6), (Integer) rs.getObject(7)))
                .optional()
                .orElseThrow(() -> new SettlementFileNotFoundException(id));
    }

    /** Keeps only the last path segment and safe characters: "../../etc/passwd" must not become a path. */
    static String safeName(String original) throws IOException {
        if (original == null || original.isBlank()) {
            return "upload.csv";
        }
        String last = Path.of(original.replace('\\', '/')).getFileName().toString();
        String cleaned = last.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.isBlank() || cleaned.startsWith(".") ? "upload.csv" : cleaned;
    }
}
