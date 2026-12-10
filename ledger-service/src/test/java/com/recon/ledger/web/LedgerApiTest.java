package com.recon.ledger.web;

import static org.assertj.core.api.Assertions.assertThat;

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

/** The HTTP contract: status codes, JSON shapes and the money-safety settings. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class LedgerApiTest {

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

    // ── POST /entries ────────────────────────────────────────────────────────

    @Test
    void anAccountCanBeLookedUpByCode() {
        assertThat(mvc.get().uri("/accounts?code=recon_write_off")).hasStatusOk()
                .bodyJson().extractingPath("$.type").isEqualTo("EXPENSE");
        assertThat(mvc.get().uri("/accounts?code=bank_overpayment_payable")).hasStatusOk()
                .bodyJson().extractingPath("$.type").isEqualTo("LIABILITY");
        assertThat(mvc.get().uri("/accounts?code=no_such_account")).hasStatus(org.springframework.http.HttpStatus.NOT_FOUND);
    }

    @Test
    void postsABalancedEntryAndReturns201WithItsId() {
        assertThat(postEntry(entry(100_000, 100_000)))
                .hasStatus(HttpStatus.CREATED)
                .bodyJson().extractingPath("$.entryId").asNumber().isNotNull();

        assertThat(mvc.get().uri("/accounts/{id}/balance", bank))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"accountId": %d, "type": "ASSET", "currency": "INR",
                         "totalDebits": 100000, "totalCredits": 0, "balance": 100000}""".formatted(bank));
    }

    @Test
    void unbalancedEntryIs422WithAProblemDetail() {
        assertThat(postEntry(entry(100_000, 99_999)))
                .hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"status": 422, "title": "Entry does not balance"}""");
    }

    @Test
    void unknownAccountIs404() {
        String body = """
                {"description": "ghost", "postings": [
                  {"accountId": %d,  "direction": "DEBIT",  "amount": 500, "currency": "INR"},
                  {"accountId": 999999, "direction": "CREDIT", "amount": 500, "currency": "INR"}]}""".formatted(bank);
        assertThat(postEntry(body)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void decimalAmountIsRejectedNotTruncated() {
        // Without accept-float-as-int=false, Jackson turns 100.75 into 100: 75 paise silently vanish.
        String body = entry(100_000, 100_000).replaceFirst("\"amount\": 100000", "\"amount\": 100000.75");
        assertThat(postEntry(body)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(balanceOf(bank)).isZero();
    }

    @Test
    void misspelledFieldIsRejected() {
        // "refrence" is optional, so no null-check would catch it: only fail-on-unknown-properties does.
        // Without it, the entry would be saved with no reference and recon (M6) could never match it.
        String body = entry(100_000, 100_000).replaceFirst("\"reference\"", "\"refrence\"");
        assertThat(postEntry(body)).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void missingAmountIs400NotZero() {
        String body = """
                {"description": "no amount", "postings": [
                  {"accountId": %d, "direction": "DEBIT", "currency": "INR"},
                  {"accountId": %d, "direction": "CREDIT", "amount": 500, "currency": "INR"}]}""".formatted(bank, merchant);
        assertThat(postEntry(body))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.detail").asString().contains("postings[0].amount");
    }

    @Test
    void negativeAmountAndUnknownDirectionAre400() {
        assertThat(postEntry(entry(-500, -500))).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(postEntry(entry(500, 500).replaceFirst("DEBIT", "SIDEWAYS"))).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void malformedJsonIs400() {
        assertThat(postEntry("{ not json")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    // ── reversal ─────────────────────────────────────────────────────────────

    @Test
    void reversalIs201AndASecondReversalIs409() {
        long entryId = Long.parseLong(contentOf(postEntry(entry(1_000, 1_000))).replaceAll("\\D", ""));

        assertThat(reverse(entryId)).hasStatus(HttpStatus.CREATED);
        assertThat(reverse(entryId)).hasStatus(HttpStatus.CONFLICT);
        assertThat(balanceOf(bank)).isZero();
    }

    @Test
    void reversingAMissingEntryIs404() {
        assertThat(reverse(888_888)).hasStatus(HttpStatus.NOT_FOUND);
    }

    // ── GET /accounts/{id}/... ───────────────────────────────────────────────

    @Test
    void postingsArePagedNewestFirst() {
        postEntry(entry(100, 100));
        postEntry(entry(200, 200));
        postEntry(entry(300, 300));

        MvcTestResult page1 = mvc.get().uri("/accounts/{id}/postings?limit=2", bank).exchange();
        assertThat(page1).hasStatusOk().bodyJson().extractingPath("$.postings[*].amount").isEqualTo(java.util.List.of(300, 200));
        long next = ((Number) com.jayway.jsonpath.JsonPath.read(contentOf(page1), "$.nextBefore")).longValue();

        MvcTestResult page2 = mvc.get().uri("/accounts/{id}/postings?limit=2&before={b}", bank, next).exchange();
        assertThat(page2).hasStatusOk().bodyJson().extractingPath("$.postings[*].amount").isEqualTo(java.util.List.of(100));
        assertThat(page2).bodyJson().extractingPath("$.nextBefore").isNull();
    }

    @Test
    void unknownAccountBalanceIs404AndBadLimitIs400() {
        assertThat(mvc.get().uri("/accounts/777777/balance")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri("/accounts/{id}/postings?limit=0", bank)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.get().uri("/accounts/{id}/postings?limit=5000", bank)).hasStatus(HttpStatus.BAD_REQUEST);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private String entry(long debit, long credit) {
        return """
                {"description": "capture", "reference": "pay_1", "postings": [
                  {"accountId": %d, "direction": "DEBIT",  "amount": %d, "currency": "INR"},
                  {"accountId": %d, "direction": "CREDIT", "amount": %d, "currency": "INR"}]}"""
                .formatted(bank, debit, merchant, credit);
    }

    private MvcTestResult postEntry(String json) {
        return mvc.post().uri("/entries").header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult reverse(long entryId) {
        return mvc.post().uri("/entries/{id}/reversal", entryId)
                .header("Idempotency-Key", java.util.UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"test\"}").exchange();
    }

    private long balanceOf(long accountId) {
        String json = contentOf(mvc.get().uri("/accounts/{id}/balance", accountId).exchange());
        return ((Number) com.jayway.jsonpath.JsonPath.read(json, "$.balance")).longValue();
    }

    private static String contentOf(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private long newAccount(String type) {
        return jdbc.sql("INSERT INTO accounts (code, name, type, currency) VALUES (:code, 'test', :type, 'INR') RETURNING id")
                .param("code", "test_" + UUID.randomUUID())
                .param("type", type)
                .query(Long.class)
                .single();
    }
}
