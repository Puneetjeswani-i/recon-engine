package com.recon.ledger.persistence;

import com.recon.ledger.domain.Account;
import com.recon.ledger.domain.AccountPosting;
import com.recon.ledger.domain.AccountType;
import com.recon.ledger.domain.Direction;
import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.domain.Posting;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Plain SQL access to the ledger tables. No business rules here, and no transactions either:
 * {@code LedgerService} decides what must happen together.
 * There is deliberately no update or delete method. The journal is append-only.
 */
@Repository
public class LedgerRepository {

    private final JdbcClient jdbc;

    public LedgerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ── accounts ─────────────────────────────────────────────────────────────

    public Optional<Account> findAccount(long id) {
        return jdbc.sql("SELECT id, code, name, type, currency FROM accounts WHERE id = :id")
                .param("id", id)
                .query(LedgerRepository::mapAccount)
                .optional();
    }

    public List<Account> findAccounts(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT id, code, name, type, currency FROM accounts WHERE id IN (:ids)")
                .param("ids", ids)
                .query(LedgerRepository::mapAccount)
                .list();
    }

    public Optional<Account> findAccountByCode(String code) {
        return jdbc.sql("SELECT id, code, name, type, currency FROM accounts WHERE code = :code")
                .param("code", code)
                .query(LedgerRepository::mapAccount)
                .optional();
    }

    // ── writing the journal ──────────────────────────────────────────────────

    /** Inserts the entry header and returns its generated id. Postings are inserted separately. */
    public long insertEntry(JournalEntry entry) {
        return jdbc.sql("""
                        INSERT INTO journal_entries (description, reference, reverses_entry_id)
                        VALUES (:description, :reference, :reversesEntryId)
                        RETURNING id""")
                .param("description", entry.description())
                .param("reference", entry.reference())
                .param("reversesEntryId", entry.reversesEntryId())
                .query(Long.class)
                .single();
    }

    public void insertPosting(long entryId, Posting posting) {
        jdbc.sql("""
                        INSERT INTO postings (entry_id, account_id, direction, amount, currency)
                        VALUES (:entryId, :accountId, :direction, :amount, :currency)""")
                .param("entryId", entryId)
                .param("accountId", posting.accountId())
                .param("direction", posting.direction().name())
                .param("amount", posting.amount())
                .param("currency", posting.currency())
                .update();
    }

    // ── reading the journal ──────────────────────────────────────────────────

    public boolean entryExists(long entryId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM journal_entries WHERE id = :id)")
                .param("id", entryId)
                .query(Boolean.class)
                .single();
    }

    public List<Posting> findPostingsOfEntry(long entryId) {
        return jdbc.sql("SELECT account_id, direction, amount, currency FROM postings WHERE entry_id = :id ORDER BY id")
                .param("id", entryId)
                .query((rs, n) -> new Posting(
                        rs.getLong("account_id"),
                        Direction.valueOf(rs.getString("direction")),
                        rs.getLong("amount"),
                        rs.getString("currency")))
                .list();
    }

    /**
     * Total debits and credits of one account, summed in the database.
     * Postgres returns SUM(bigint) as NUMERIC (it can exceed a bigint), so we read it as BigDecimal
     * and convert with longValueExact(): if it ever doesn't fit, we get an error, never a wrong number.
     */
    public long[] sumDebitsAndCredits(long accountId) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(amount) FILTER (WHERE direction = 'DEBIT'),  0) AS debits,
                               COALESCE(SUM(amount) FILTER (WHERE direction = 'CREDIT'), 0) AS credits
                        FROM postings
                        WHERE account_id = :id""")
                .param("id", accountId)
                .query((rs, n) -> new long[] {
                        rs.getBigDecimal("debits").longValueExact(),
                        rs.getBigDecimal("credits").longValueExact()})
                .single();
    }

    /**
     * An account's postings, newest first, one page at a time.
     * Keyset pagination: pass the smallest postingId you have seen as {@code beforePostingId} for the next page.
     * (Unlike OFFSET, this stays fast on page 10,000 and never skips or repeats rows while new postings arrive.)
     */
    public List<AccountPosting> findPostingsOfAccount(long accountId, Long beforePostingId, int limit) {
        return jdbc.sql("""
                        SELECT p.id, p.entry_id, e.description, e.reference, p.direction, p.amount, p.currency, p.created_at
                        FROM postings p
                        JOIN journal_entries e ON e.id = p.entry_id
                        WHERE p.account_id = :accountId
                          AND (CAST(:before AS BIGINT) IS NULL OR p.id < :before)
                        ORDER BY p.id DESC
                        LIMIT :limit""")
                .param("accountId", accountId)
                .param("before", beforePostingId)
                .param("limit", limit)
                .query((rs, n) -> new AccountPosting(
                        rs.getLong("id"),
                        rs.getLong("entry_id"),
                        rs.getString("description"),
                        rs.getString("reference"),
                        Direction.valueOf(rs.getString("direction")),
                        rs.getLong("amount"),
                        rs.getString("currency"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    private static Account mapAccount(ResultSet rs, int rowNum) throws SQLException {
        return new Account(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                AccountType.valueOf(rs.getString("type")),
                rs.getString("currency"));
    }
}
