-- V4: balance snapshots (ADR 0001). One row per account with running totals, so reading a balance
-- is one row lookup instead of a SUM over every posting the account ever had.
--
-- This table is a CACHE of the postings, never the source of truth: for every account,
-- total_debits / total_credits must equal the SUM of its postings. Tests check that invariant.
--
-- Updated only by atomic statements (total = total + delta), netted per account, in ascending
-- account_id order, as the last step before COMMIT. See docs/adr/0001-locking.md.
-- BIGINT overflow raises "bigint out of range" in Postgres: it errors, it never wraps.
CREATE TABLE account_balances (
    account_id     BIGINT      PRIMARY KEY REFERENCES accounts (id),
    total_debits   BIGINT      NOT NULL DEFAULT 0 CHECK (total_debits  >= 0),
    total_credits  BIGINT      NOT NULL DEFAULT 0 CHECK (total_credits >= 0),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Backfill from the postings that already exist, so the snapshot starts out correct.
INSERT INTO account_balances (account_id, total_debits, total_credits)
SELECT a.id,
       COALESCE(SUM(p.amount) FILTER (WHERE p.direction = 'DEBIT'),  0),
       COALESCE(SUM(p.amount) FILTER (WHERE p.direction = 'CREDIT'), 0)
FROM accounts a
LEFT JOIN postings p ON p.account_id = a.id
GROUP BY a.id;
