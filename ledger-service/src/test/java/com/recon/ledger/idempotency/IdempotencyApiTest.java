package com.recon.ledger.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** "Duplicate requests never double-post" (M2 Done-when), proven over HTTP. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class IdempotencyApiTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    long bank;
    long merchant;

    @BeforeEach
    void freshAccounts() {
        bank = newAccount("ASSET");
        merchant = newAccount("LIABILITY");
    }

    @Test
    void retryWithSameKeyReturnsTheOriginalResponseAndPostsOnce() {
        String key = UUID.randomUUID().toString();

        MvcTestResult first = post(key, entry(100_000));
        MvcTestResult retry = post(key, entry(100_000));

        assertThat(first).hasStatus(HttpStatus.CREATED).doesNotContainHeader("Idempotent-Replayed");
        assertThat(retry).hasStatus(HttpStatus.CREATED).hasHeader("Idempotent-Replayed", "true");
        assertThat(body(retry)).isEqualTo(body(first));          // byte-for-byte the same answer
        assertThat(balanceOf(bank)).isEqualTo(100_000);           // money moved ONCE, not twice
    }

    @Test
    void retryWithDifferentWhitespaceStillCountsAsTheSameRequest() {
        String key = UUID.randomUUID().toString();
        post(key, entry(100_000));

        String sameButReformatted = entry(100_000).replace("\n", " ").replace(": ", ":");
        assertThat(post(key, sameButReformatted)).hasStatus(HttpStatus.CREATED).hasHeader("Idempotent-Replayed", "true");
        assertThat(balanceOf(bank)).isEqualTo(100_000);
    }

    @Test
    void sameKeyWithADifferentBodyIs422() {
        String key = UUID.randomUUID().toString();
        post(key, entry(100_000));

        assertThat(post(key, entry(50_000)))     // client bug: reused the key for another payment
                .hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .bodyJson().extractingPath("$.title").isEqualTo("Idempotency-Key reused");
        assertThat(balanceOf(bank)).isEqualTo(100_000);
    }

    @Test
    void differentKeysAreDifferentPaymentsEvenWithTheSameBody() {
        post(UUID.randomUUID().toString(), entry(100_000));
        post(UUID.randomUUID().toString(), entry(100_000));

        assertThat(balanceOf(bank)).isEqualTo(200_000); // two real payments of ₹1000
    }

    @Test
    void missingKeyIs400() {
        assertThat(mvc.post().uri("/entries").contentType(MediaType.APPLICATION_JSON).content(entry(100)))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(balanceOf(bank)).isZero();
    }

    @Test
    void blankOrOverlongKeyIs400() {
        assertThat(post("has spaces", entry(100))).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("x".repeat(256), entry(100))).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void aFailedRequestIsNotRememberedSoTheClientCanFixAndRetry() {
        String key = UUID.randomUUID().toString();
        String unbalanced = entry(100_000).replaceFirst("\"amount\": 100000", "\"amount\": 99999");

        assertThat(post(key, unbalanced)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
        // The 422's transaction rolled back, key included. So the same key with a corrected body just works.
        assertThat(post(key, entry(100_000))).hasStatus(HttpStatus.CREATED).doesNotContainHeader("Idempotent-Replayed");
        assertThat(balanceOf(bank)).isEqualTo(100_000);
    }

    @Test
    void reversalIsIdempotentToo() {
        long entryId = ((Number) JsonPath.read(body(post(UUID.randomUUID().toString(), entry(1_000))), "$.entryId")).longValue();
        String key = UUID.randomUUID().toString();

        MvcTestResult first = reverse(key, entryId);
        MvcTestResult retry = reverse(key, entryId);

        assertThat(first).hasStatus(HttpStatus.CREATED);
        assertThat(retry).hasStatus(HttpStatus.CREATED).hasHeader("Idempotent-Replayed", "true"); // not 409
        assertThat(body(retry)).isEqualTo(body(first));
        assertThat(balanceOf(bank)).isZero();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private String entry(long paise) {
        return """
                {"description": "capture", "reference": "pay_1", "postings": [
                  {"accountId": %d, "direction": "DEBIT",  "amount": %d, "currency": "INR"},
                  {"accountId": %d, "direction": "CREDIT", "amount": %d, "currency": "INR"}]}"""
                .formatted(bank, paise, merchant, paise);
    }

    private MvcTestResult post(String key, String json) {
        return mvc.post().uri("/entries").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult reverse(String key, long entryId) {
        return mvc.post().uri("/entries/{id}/reversal", entryId).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"duplicate\"}").exchange();
    }

    private long balanceOf(long accountId) {
        return ((Number) JsonPath.read(body(mvc.get().uri("/accounts/{id}/balance", accountId).exchange()), "$.balance"))
                .longValue();
    }

    private static String body(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private long newAccount(String type) {
        return jdbc.sql("INSERT INTO accounts (code, name, type, currency) VALUES (:code, 'test', :type, 'INR') RETURNING id")
                .param("code", "test_" + UUID.randomUUID()).param("type", type)
                .query(Long.class).single();
    }
}
