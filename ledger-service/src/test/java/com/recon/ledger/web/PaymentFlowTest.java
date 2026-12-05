package com.recon.ledger.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * M1 "Done when": one full payment (capture → fee → GST → merchant payout) posted through the API
 * against the five seeded accounts, ending with exactly the balances worked out by hand.
 *
 * <pre>
 *   Customer pays ₹1000.00. MDR 2% = ₹20.00. GST 18% of the fee = ₹3.60. Merchant receives ₹976.40.
 *
 *   #  entry        debit                     credit                    paise
 *   1  capture      bank_settlement_clearing  merchant_payable          100000
 *   2  MDR fee      merchant_payable          pg_fees                     2000
 *   3  GST on fee   merchant_payable          gst_payable                  360
 *   4  payout       merchant_payable          bank_settlement_clearing   97640
 * </pre>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class PaymentFlowTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Test
    void fullPaymentPostsCorrectlyAndEveryBalanceIsExact() {
        long bank = accountId("bank_settlement_clearing");
        long merchant = accountId("merchant_payable");
        long fees = accountId("pg_fees");
        long gst = accountId("gst_payable");
        long customer = accountId("customer_payable");

        post("Payment captured", bank, merchant, 100_000);
        post("MDR fee 2%", merchant, fees, 2_000);
        post("GST 18% on MDR fee", merchant, gst, 360);
        post("Merchant payout", merchant, bank, 97_640);

        assertBalance(bank,     100_000, 97_640, 2_360);   // ₹23.60 left in our bank = fee + GST
        assertBalance(merchant, 100_000, 100_000, 0);      // merchant fully paid; we owe them nothing
        assertBalance(fees,     0, 2_000, 2_000);          // we earned ₹20.00
        assertBalance(gst,      0, 360, 360);              // we owe the government ₹3.60
        assertBalance(customer, 0, 0, 0);                  // untouched: no refund happened

        // What we HAVE equals what we OWE plus what we EARNED: the accounting equation.
        long assets = balance(bank);
        long liabilities = balance(merchant) + balance(gst) + balance(customer);
        long revenue = balance(fees);
        assertThat(assets).isEqualTo(liabilities + revenue);

        // Across the whole ledger not one paisa was created or destroyed (the invariant M3 will fuzz).
        long net = jdbc.sql("SELECT COALESCE(SUM(CASE direction WHEN 'DEBIT' THEN amount ELSE -amount END), 0) FROM postings")
                .query(Long.class).single();
        assertThat(net).isZero();

        // The balance snapshots (M2) agree with the postings for every account.
        long disagreeing = jdbc.sql("""
                        SELECT count(*) FROM accounts a
                        LEFT JOIN account_balances b ON b.account_id = a.id
                        LEFT JOIN (SELECT account_id,
                                          SUM(amount) FILTER (WHERE direction = 'DEBIT')  AS d,
                                          SUM(amount) FILTER (WHERE direction = 'CREDIT') AS c
                                   FROM postings GROUP BY account_id) s ON s.account_id = a.id
                        WHERE COALESCE(b.total_debits, 0) <> COALESCE(s.d, 0)
                           OR COALESCE(b.total_credits, 0) <> COALESCE(s.c, 0)""")
                .query(Long.class).single();
        assertThat(disagreeing).isZero();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void post(String description, long debitAccount, long creditAccount, long paise) {
        String body = """
                {"description": "%s", "reference": "pay_flow_1", "postings": [
                  {"accountId": %d, "direction": "DEBIT",  "amount": %d, "currency": "INR"},
                  {"accountId": %d, "direction": "CREDIT", "amount": %d, "currency": "INR"}]}"""
                .formatted(description, debitAccount, paise, creditAccount, paise);
        assertThat(mvc.post().uri("/entries").header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(body))
                .hasStatus(HttpStatus.CREATED);
    }

    private void assertBalance(long accountId, long debits, long credits, long balance) {
        assertThat(mvc.get().uri("/accounts/{id}/balance", accountId))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"totalDebits": %d, "totalCredits": %d, "balance": %d}""".formatted(debits, credits, balance));
    }

    private long balance(long accountId) {
        try {
            String json = mvc.get().uri("/accounts/{id}/balance", accountId).exchange().getResponse().getContentAsString();
            return ((Number) JsonPath.read(json, "$.balance")).longValue();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private long accountId(String code) {
        return jdbc.sql("SELECT id FROM accounts WHERE code = :code").param("code", code).query(Long.class).single();
    }
}
