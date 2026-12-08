-- M5: bank settlement files and their lines.

-- One row per file received. sha256 is UNIQUE: the exact same file can't be imported twice.
CREATE TABLE settlement_files (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    file_name     TEXT        NOT NULL,
    sha256        CHAR(64)    NOT NULL UNIQUE,
    data_lines    INTEGER     NOT NULL,                 -- lines after the header
    status        TEXT        NOT NULL CHECK (status IN ('IMPORTING', 'COMPLETED', 'FAILED')),
    imported      INTEGER,                              -- filled when COMPLETED
    rejected      INTEGER,
    received_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at   TIMESTAMPTZ
);

-- Every good line, twice over: `raw` exactly as the bank sent it (evidence; re-parse after a parser fix),
-- and the normalized columns that matching (M6) uses. Amounts in paise.
CREATE TABLE settlement_lines (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    file_id          BIGINT  NOT NULL REFERENCES settlement_files (id),
    line_number      INTEGER NOT NULL,                  -- physical line in the file (header = 1)
    raw              TEXT    NOT NULL,
    settlement_date  DATE    NOT NULL,
    utr              TEXT    NOT NULL,                  -- the payout this line was paid in
    bank_ref         TEXT    NOT NULL,                  -- as the bank wrote it
    payment_id       TEXT    NOT NULL,                  -- normalized: our id (HDFC/261208/3F2A → pay_3f2a)
    txn_date         DATE    NOT NULL,
    type             TEXT    NOT NULL CHECK (type IN ('SALE', 'REFUND', 'CHARGEBACK')),
    gross            BIGINT  NOT NULL CHECK (gross > 0),
    fee              BIGINT  NOT NULL CHECK (fee >= 0),
    gst              BIGINT  NOT NULL CHECK (gst >= 0),
    net              BIGINT  NOT NULL,
    -- the safety net under restarts: a line can only ever be stored once per file
    UNIQUE (file_id, line_number)
);

CREATE INDEX idx_settlement_lines_payment ON settlement_lines (payment_id);
CREATE INDEX idx_settlement_lines_utr ON settlement_lines (utr);

-- Lines that couldn't be parsed: kept with the reason, a work queue for ops.
CREATE TABLE settlement_rejects (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    file_id      BIGINT  NOT NULL REFERENCES settlement_files (id),
    line_number  INTEGER NOT NULL,
    raw          TEXT    NOT NULL,
    reason       TEXT    NOT NULL,
    UNIQUE (file_id, line_number)
);
