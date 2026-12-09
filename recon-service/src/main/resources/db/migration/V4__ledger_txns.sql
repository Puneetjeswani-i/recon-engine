-- M6: recon's own copy of the INTERNAL side, built from the ledger's EntryPosted events (Kafka, at-least-once).
-- Only entries that move money through the bank are kept: captures, refunds, chargebacks.

CREATE TABLE ledger_txns (
    entry_id     BIGINT      PRIMARY KEY,               -- the ledger's journal entry
    event_id     UUID        NOT NULL UNIQUE,           -- dedupe: a redelivered event is ignored
    payment_id   TEXT        NOT NULL,
    kind         TEXT        NOT NULL CHECK (kind IN ('CAPTURE', 'REFUND', 'CHARGEBACK')),
    amount       BIGINT      NOT NULL CHECK (amount > 0),   -- what went through bank_settlement_clearing
    currency     CHAR(3)     NOT NULL,
    txn_date     DATE        NOT NULL,                  -- business date in India (IST)
    received_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_ledger_txns_date ON ledger_txns (txn_date);
CREATE INDEX idx_ledger_txns_payment ON ledger_txns (payment_id);

-- A reversal cancels an entry. Kept separately because it can arrive BEFORE the entry it reverses:
-- the reversal's Kafka key differs from the payment's, so it may sit on another partition.
CREATE TABLE ledger_reversals (
    reversed_entry_id  BIGINT      PRIMARY KEY,
    reversal_entry_id  BIGINT      NOT NULL UNIQUE,
    received_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
