-- M6: reconciliation runs. A run is a first-class record: its period, when it ran, and an outcome for every
-- transaction and bank line in that period. Results are never edited; re-running creates a NEW run.

CREATE TABLE recon_runs (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    period_from     DATE        NOT NULL,             -- transaction dates, inclusive
    period_to       DATE        NOT NULL,
    status          TEXT        NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED')),
    internal_count  INTEGER,                          -- ledger txns considered
    bank_count      INTEGER,                          -- settlement lines considered
    started_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at     TIMESTAMPTZ,
    CHECK (period_from <= period_to)
);

-- One row per outcome. A MATCHED row points at both sides; the others at one side only.
CREATE TABLE match_results (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id              BIGINT NOT NULL REFERENCES recon_runs (id),
    outcome             TEXT   NOT NULL CHECK (outcome IN ('MATCHED', 'UNMATCHED_INTERNAL', 'UNMATCHED_BANK', 'DUPLICATE')),
    rule                TEXT,                         -- which rule decided it (null for leftovers)
    entry_id            BIGINT,                       -- ledger side
    settlement_line_id  BIGINT REFERENCES settlement_lines (id),
    payment_id          TEXT   NOT NULL,
    type                TEXT   NOT NULL,              -- SALE / REFUND / CHARGEBACK
    amount              BIGINT NOT NULL,
    CHECK (entry_id IS NOT NULL OR settlement_line_id IS NOT NULL)
);

CREATE INDEX idx_match_results_run ON match_results (run_id, outcome);
CREATE INDEX idx_settlement_lines_txn_date ON settlement_lines (txn_date);
