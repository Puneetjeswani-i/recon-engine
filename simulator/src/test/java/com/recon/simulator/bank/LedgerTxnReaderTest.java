package com.recon.simulator.bank;

import com.recon.banksim.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Against a minimal copy of the ledger's tables (the simulator doesn't run the ledger's migrations). */
@Testcontainers
class LedgerTxnReaderTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Test
    void readsCapturesRefundsAndChargebacksAgainstTheBankInTheDateRange() throws Exception {
        try (Connection db = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
            db.createStatement().execute("""
                    CREATE TABLE accounts (id BIGINT PRIMARY KEY, code TEXT);
                    CREATE TABLE journal_entries (id BIGINT PRIMARY KEY, reference TEXT, reverses_entry_id BIGINT, created_at TIMESTAMPTZ);
                    CREATE TABLE postings (entry_id BIGINT, account_id BIGINT, amount BIGINT);
                    INSERT INTO accounts VALUES (1, 'bank_settlement_clearing'), (2, 'merchant_payable:m:INR');
                    -- times in UTC; IST = UTC+5:30, so 2026-12-08T20:00Z is already the 9th in India
                    INSERT INTO journal_entries VALUES
                      (1, 'capture:pay_a',    NULL, '2026-12-08T05:00:00Z'),
                      (2, 'refund:pay_a',     NULL, '2026-12-08T06:00:00Z'),
                      (3, 'chargeback:pay_b', NULL, '2026-12-08T07:00:00Z'),
                      (4, 'capture:pay_c',    NULL, '2026-12-08T20:00:00Z'),
                      (5, NULL,               NULL, '2026-12-08T08:00:00Z'),
                      (6, 'capture:pay_d',    NULL, '2026-12-07T10:00:00Z'),
                      (7, 'Reversal of 1',    1,    '2026-12-08T09:00:00Z');
                    INSERT INTO postings VALUES
                      (1, 1, 100000), (1, 2, 100000),
                      (2, 2, 30000),  (2, 1, 30000),
                      (3, 2, 5000),   (3, 1, 5000),
                      (4, 1, 777),    (4, 2, 777),
                      (5, 1, 1),      (5, 2, 1),
                      (6, 1, 2),      (6, 2, 2),
                      (7, 1, 100000), (7, 2, 100000);
                    """);

            var txns = LedgerTxnReader.read(db, LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 8));

            assertThat(txns).containsExactly(
                    new LedgerTxn(LedgerTxn.Kind.CAPTURE, "pay_a", 100_000, LocalDate.of(2026, 12, 8), "m"),
                    new LedgerTxn(LedgerTxn.Kind.REFUND, "pay_a", 30_000, LocalDate.of(2026, 12, 8), "m"),
                    new LedgerTxn(LedgerTxn.Kind.CHARGEBACK, "pay_b", 5_000, LocalDate.of(2026, 12, 8), "m"));
        }
    }
}
