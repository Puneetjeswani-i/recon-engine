package com.recon.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Proves the safety rules that live in the database itself (V2__ledger_core.sql),
 * so they hold even if Java code has a bug or someone runs SQL by hand.
 */
@SpringBootTest
@Testcontainers
class LedgerSchemaTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    JdbcClient jdbc;

    long entryId;
    long postingId;

    @BeforeEach
    void insertOneEntry() {
        entryId = jdbc.sql("INSERT INTO journal_entries (description) VALUES ('test') RETURNING id")
                .query(Long.class).single();
        postingId = jdbc.sql("""
                        INSERT INTO postings (entry_id, account_id, direction, amount, currency)
                        VALUES (:entry, (SELECT id FROM accounts WHERE code = 'merchant_payable'), 'CREDIT', 100000, 'INR')
                        RETURNING id""")
                .param("entry", entryId)
                .query(Long.class).single();
    }

    @Test
    void seedsThePaymentFlowAndReconAdjustmentAccounts() {
        var codes = jdbc.sql("SELECT code || ':' || type FROM accounts ORDER BY code").query(String.class).list();

        assertThat(codes).containsExactly(
                "bank_overpayment_payable:LIABILITY",   // V8: recon adjustments
                "bank_settlement_clearing:ASSET",
                "customer_payable:LIABILITY",
                "gst_payable:LIABILITY",
                "merchant_payable:LIABILITY",
                "pg_fees:REVENUE",
                "recon_suspense:LIABILITY",             // V8
                "recon_write_off:EXPENSE");             // V8
    }

    @Test
    void postingsCannotBeUpdated() {
        assertThatThrownBy(() -> jdbc.sql("UPDATE postings SET amount = 1 WHERE id = :id").param("id", postingId).update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
    }

    @Test
    void postingsCannotBeDeleted() {
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM postings WHERE id = :id").param("id", postingId).update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
    }

    @Test
    void journalEntriesCannotBeUpdatedOrDeleted() {
        assertThatThrownBy(() -> jdbc.sql("UPDATE journal_entries SET description = 'x' WHERE id = :id").param("id", entryId).update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM journal_entries WHERE id = :id").param("id", entryId).update())
                .hasMessageContaining("append-only");
    }

    @Test
    void journalCannotBeTruncated() {
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE postings").update())
                .hasMessageContaining("append-only");
    }

    @Test
    void amountMustBePositive() {
        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT INTO postings (entry_id, account_id, direction, amount, currency)
                        VALUES (:entry, (SELECT id FROM accounts WHERE code = 'pg_fees'), 'DEBIT', -500, 'INR')""")
                .param("entry", entryId).update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("amount");
    }

    @Test
    void anEntryCanBeReversedOnlyOnce() {
        jdbc.sql("INSERT INTO journal_entries (description, reverses_entry_id) VALUES ('reversal 1', :id)")
                .param("id", entryId).update();

        assertThatThrownBy(() -> jdbc.sql("INSERT INTO journal_entries (description, reverses_entry_id) VALUES ('reversal 2', :id)")
                .param("id", entryId).update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("reverses_entry_id");
    }
}
