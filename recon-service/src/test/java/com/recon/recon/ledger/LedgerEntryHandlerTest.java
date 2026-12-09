package com.recon.recon.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.common.events.EntryPosted;
import com.recon.recon.ledger.LedgerEntryHandler.Outcome;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@Testcontainers
class LedgerEntryHandlerTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final AtomicLong ENTRY_IDS = new AtomicLong(1_000);

    @Autowired
    LedgerEntryHandler handler;

    @Autowired
    JdbcClient jdbc;

    @Test
    void captureIsStoredAsItsBankAmountOnItsIndianBusinessDate() {
        String pay = "pay_" + UUID.randomUUID();
        // 20:00 UTC on the 8th is 01:30 IST on the 9th
        var e = capture(pay, 100_000, Instant.parse("2026-12-08T20:00:00Z"));

        assertThat(handler.handle(e)).isEqualTo(Outcome.STORED);

        var row = jdbc.sql("SELECT payment_id, kind, amount, currency, txn_date FROM ledger_txns WHERE entry_id = :id")
                .param("id", e.entryId())
                .query((rs, n) -> List.of(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getObject(5, LocalDate.class)))
                .single();
        assertThat(row).containsExactly(pay, "CAPTURE", 100_000L, "INR", LocalDate.of(2026, 12, 9));
    }

    @Test
    void theMerchantComesFromTheMerchantPayablePosting() {
        String pay = "pay_" + UUID.randomUUID();
        var c = capture(pay, 10_000, Instant.parse("2026-12-08T05:00:00Z"));
        var r = moneyBack("refund", pay, 3_000);
        handler.handle(c);
        handler.handle(r);

        assertThat(jdbc.sql("SELECT merchant_id FROM ledger_txns WHERE payment_id = :p ORDER BY entry_id")
                .param("p", pay).query(String.class).list()).containsExactly("m", "m");
    }

    @Test
    void refundAndChargebackAreStoredWithTheirBankAmount() {
        String pay = "pay_" + UUID.randomUUID();
        assertThat(handler.handle(moneyBack("refund", pay, 30_000))).isEqualTo(Outcome.STORED);
        assertThat(handler.handle(moneyBack("chargeback", pay, 70_000))).isEqualTo(Outcome.STORED);

        assertThat(jdbc.sql("SELECT kind || ':' || amount FROM ledger_txns WHERE payment_id = :p ORDER BY entry_id")
                .param("p", pay).query(String.class).list()).containsExactly("REFUND:30000", "CHARGEBACK:70000");
    }

    @Test
    void redeliveredEventChangesNothing() {
        var e = capture("pay_" + UUID.randomUUID(), 5_000, Instant.now());

        assertThat(handler.handle(e)).isEqualTo(Outcome.STORED);
        assertThat(handler.handle(e)).isEqualTo(Outcome.DUPLICATE);
        assertThat(jdbc.sql("SELECT count(*) FROM ledger_txns WHERE event_id = :id").param("id", e.eventId())
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void entriesThatDontTouchTheBankAreIgnored() {
        var manual = new EntryPosted(UUID.randomUUID(), 1, Instant.now(), ENTRY_IDS.incrementAndGet(), "fee correction",
                "adj_42", null, List.of(
                new EntryPosted.Line("pg_fees", "DEBIT", 100, "INR"),
                new EntryPosted.Line("merchant_payable:m:INR", "CREDIT", 100, "INR")));

        assertThat(handler.handle(manual)).isEqualTo(Outcome.IGNORED);
    }

    @Test
    void reversalIsRecordedEvenIfItArrivesBeforeTheEntryItReverses() {
        var capture = capture("pay_" + UUID.randomUUID(), 1_000, Instant.now());
        var reversal = new EntryPosted(UUID.randomUUID(), 1, Instant.now(), ENTRY_IDS.incrementAndGet(),
                "Reversal of entry " + capture.entryId(), null, capture.entryId(), List.of(
                new EntryPosted.Line("bank_settlement_clearing", "CREDIT", 1_000, "INR"),
                new EntryPosted.Line("merchant_payable:m:INR", "DEBIT", 1_000, "INR")));

        assertThat(handler.handle(reversal)).isEqualTo(Outcome.REVERSAL);   // first, out of order
        assertThat(handler.handle(capture)).isEqualTo(Outcome.STORED);
        assertThat(handler.handle(reversal)).isEqualTo(Outcome.DUPLICATE);

        assertThat(jdbc.sql("SELECT reversal_entry_id FROM ledger_reversals WHERE reversed_entry_id = :id")
                .param("id", capture.entryId()).query(Long.class).single()).isEqualTo(reversal.entryId());
    }

    static EntryPosted capture(String paymentId, long amount, Instant at) {
        return new EntryPosted(UUID.randomUUID(), 1, at, ENTRY_IDS.incrementAndGet(), "Payment captured " + paymentId,
                "capture:" + paymentId, null, List.of(
                new EntryPosted.Line("bank_settlement_clearing", "DEBIT", amount, "INR"),
                new EntryPosted.Line("merchant_payable:m:INR", "CREDIT", amount - amount / 50, "INR"),
                new EntryPosted.Line("pg_fees", "CREDIT", amount / 50, "INR")));
    }

    static EntryPosted moneyBack(String kind, String paymentId, long amount) {
        return new EntryPosted(UUID.randomUUID(), 1, Instant.now(), ENTRY_IDS.incrementAndGet(), kind + " " + paymentId,
                kind + ":" + paymentId, null, List.of(
                new EntryPosted.Line("merchant_payable:m:INR", "DEBIT", amount, "INR"),
                new EntryPosted.Line("bank_settlement_clearing", "CREDIT", amount, "INR")));
    }
}
