package com.recon.recon.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import com.recon.recon.security.Auth;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class SettlementFileApiTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    /** Uploads go to a throw-away folder, not ./data. */
    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) throws Exception {
        Path dir = java.nio.file.Files.createTempDirectory("settlement-files");
        registry.add("recon.settlement.storage-dir", dir::toString);
    }

    @Autowired
    MockMvcTester mvc;

    static final String HEADER = "settlement_date,utr,bank_ref,txn_date,type,gross,fee,gst,net";

    @Test
    void uploadImportsTheFileAndReportsCounts() throws Exception {
        List<String> lines = lines(300, 1);
        lines.set(41, "not,a,valid,line");

        MvcTestResult created = upload("hdfc-2026-12-09.csv", lines);

        assertThat(created).hasStatus(HttpStatus.CREATED);
        assertThat(created).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(created).bodyJson().extractingPath("$.fileName").isEqualTo("hdfc-2026-12-09.csv");
        assertThat(created).bodyJson().extractingPath("$.dataLines").isEqualTo(300);
        assertThat(created).bodyJson().extractingPath("$.imported").isEqualTo(299);
        assertThat(created).bodyJson().extractingPath("$.rejected").isEqualTo(1);

        Number id = (Number) com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.id");
        assertThat(mvc.get().with(Auth.maker()).uri("/settlement-files/{id}", id)).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(mvc.get().with(Auth.maker()).uri("/settlement-files/{id}/rejects", id)).hasStatusOk()
                .bodyJson().extractingPath("$[0].lineNumber").isEqualTo(43);
    }

    @Test
    void sameFileTwiceIsAConflict() {
        List<String> lines = lines(50, 2);
        assertThat(upload("a.csv", lines)).hasStatus(HttpStatus.CREATED);

        MvcTestResult again = upload("a-copy.csv", lines);

        assertThat(again).hasStatus(HttpStatus.CONFLICT);
        assertThat(again).bodyJson().extractingPath("$.title").isEqualTo("File already imported");
    }

    @Test
    void wrongHeaderIsUnprocessable() {
        var file = new MockMultipartFile("file", "icici.csv", "text/csv", "date,ref,amount\n".getBytes(StandardCharsets.UTF_8));
        assertThat(mvc.post().with(Auth.maker()).uri("/settlement-files").multipart().file(file)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    }

    @Test
    void emptyUploadIsABadRequest() {
        var file = new MockMultipartFile("file", "empty.csv", "text/csv", new byte[0]);
        assertThat(mvc.post().with(Auth.maker()).uri("/settlement-files").multipart().file(file)).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void unknownFileIsNotFound() {
        assertThat(mvc.get().with(Auth.maker()).uri("/settlement-files/{id}", 999_999)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void uploadedFileNamesCannotEscapeTheStorageFolder() throws Exception {
        assertThat(SettlementFileController.safeName("../../etc/passwd")).isEqualTo("passwd");
        assertThat(SettlementFileController.safeName("C:\\bank\\hdfc 9 Dec.csv")).isEqualTo("hdfc_9_Dec.csv");
        assertThat(SettlementFileController.safeName("..")).isEqualTo("upload.csv");
        assertThat(SettlementFileController.safeName(null)).isEqualTo("upload.csv");
    }

    private MvcTestResult upload(String name, List<String> lines) {
        String body = HEADER + "\n" + String.join("\n", lines) + "\n";
        var file = new MockMultipartFile("file", name, "text/csv", body.getBytes(StandardCharsets.UTF_8));
        return mvc.post().with(Auth.maker()).uri("/settlement-files").multipart().file(file).exchange();
    }

    private static List<String> lines(int n, long seed) {
        var random = new Random(seed);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            long gross = 1 + random.nextInt(1_000_000);
            long fee = gross * 40 / 10_000;
            long gst = fee * 18 / 100;
            out.add(String.join(",", "09-12-2026", "HDFCN2612090000001", "HDFC/261208/%016X".formatted(random.nextLong()),
                    "08-12-2026", "SALE", r(gross), r(fee), r(gst), r(gross - fee - gst)));
        }
        return out;
    }

    private static String r(long p) {
        return "%d.%02d".formatted(p / 100, p % 100);
    }
}
