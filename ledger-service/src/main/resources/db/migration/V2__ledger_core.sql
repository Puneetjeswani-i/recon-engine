-- V2: the double-entry core. accounts -> journal_entries -> postings.
-- Money is stored as BIGINT minor units (paise). Never a float, never NUMERIC with an implicit scale.

-- ─────────────────────────────────────────────────────────────────────────────
-- accounts: a named bucket that money moves into and out of.
-- `type` decides how its balance is read:
--   ASSET, EXPENSE                 balance = debits  - credits
--   LIABILITY, REVENUE, EQUITY     balance = credits - debits
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE accounts (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code        TEXT        NOT NULL UNIQUE,            -- stable machine name, e.g. 'merchant_payable'
    name        TEXT        NOT NULL,
    type        TEXT        NOT NULL CHECK (type IN ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE')),
    currency    CHAR(3)     NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),  -- ISO 4217, e.g. 'INR'
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ─────────────────────────────────────────────────────────────────────────────
-- journal_entries: one business event (a capture, a fee, a payout...).
-- The entry itself holds no money. Its postings do.
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE journal_entries (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    description        TEXT        NOT NULL,
    reference          TEXT,                            -- business id this entry is about, e.g. 'pay_abc123'
    -- A correction is a NEW entry that reverses an old one. UNIQUE: an entry can be reversed at most once.
    reverses_entry_id  BIGINT      UNIQUE REFERENCES journal_entries (id),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_journal_entries_reference ON journal_entries (reference);

-- ─────────────────────────────────────────────────────────────────────────────
-- postings: one line of an entry. "Debit account X by N paise".
-- Amount is always positive. The direction column says which side it is on.
-- The rule "debits = credits per currency, at least 2 postings" spans several rows,
-- so it is enforced in the domain (Java), not by a single-row CHECK here.
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE postings (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    entry_id    BIGINT      NOT NULL REFERENCES journal_entries (id),
    account_id  BIGINT      NOT NULL REFERENCES accounts (id),
    direction   TEXT        NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount      BIGINT      NOT NULL CHECK (amount > 0),
    currency    CHAR(3)     NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- "All postings of account X, newest first" (GET /accounts/{id}/postings) and balance sums.
CREATE INDEX idx_postings_account_id ON postings (account_id, id);
-- "All postings of entry Y" (loading an entry).
CREATE INDEX idx_postings_entry_id ON postings (entry_id);

-- ─────────────────────────────────────────────────────────────────────────────
-- Immutability, enforced by the database itself.
-- Even a bug in Java or someone running SQL by hand cannot UPDATE, DELETE or TRUNCATE the journal.
-- Corrections are new reversing entries.
-- ─────────────────────────────────────────────────────────────────────────────
CREATE FUNCTION forbid_journal_mutation() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION '% is append-only: % is not allowed. Post a reversing entry instead.', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$;

CREATE TRIGGER journal_entries_append_only
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION forbid_journal_mutation();

CREATE TRIGGER journal_entries_no_truncate
    BEFORE TRUNCATE ON journal_entries
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_journal_mutation();

CREATE TRIGGER postings_append_only
    BEFORE UPDATE OR DELETE ON postings
    FOR EACH ROW EXECUTE FUNCTION forbid_journal_mutation();

CREATE TRIGGER postings_no_truncate
    BEFORE TRUNCATE ON postings
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_journal_mutation();

-- ─────────────────────────────────────────────────────────────────────────────
-- The payment gateway's chart of accounts for the payment flow (seen from OUR books).
-- ─────────────────────────────────────────────────────────────────────────────
INSERT INTO accounts (code, name, type, currency) VALUES
    ('bank_settlement_clearing', 'Bank settlement clearing (money in our bank)', 'ASSET',     'INR'),
    ('merchant_payable',         'Owed to merchants',                            'LIABILITY', 'INR'),
    ('customer_payable',         'Owed to customers (refunds)',                  'LIABILITY', 'INR'),
    ('gst_payable',              'GST owed to the government',                   'LIABILITY', 'INR'),
    ('pg_fees',                  'Our fee income (MDR)',                         'REVENUE',   'INR');
