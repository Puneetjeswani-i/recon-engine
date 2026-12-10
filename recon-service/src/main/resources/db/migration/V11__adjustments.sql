-- M8: an adjustment corrects the money for a break, under FOUR EYES: a maker proposes, a DIFFERENT checker
-- decides, and only an approved adjustment is posted to the ledger (as a new journal entry; nothing is edited).
CREATE TABLE adjustments (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    break_id         BIGINT NOT NULL REFERENCES breaks (id),
    type             TEXT   NOT NULL CHECK (type IN ('WRITE_OFF', 'SUSPENSE', 'REFUND_TO_BANK')),
    amount           BIGINT NOT NULL CHECK (amount > 0),        -- always the break's amount, never typed in
    currency         CHAR(3) NOT NULL DEFAULT 'INR',
    reason           TEXT   NOT NULL CHECK (length(reason) BETWEEN 1 AND 500),
    status           TEXT   NOT NULL CHECK (status IN ('PROPOSED', 'APPROVED', 'REJECTED', 'CANCELLED', 'POSTED')),
    maker_id         BIGINT NOT NULL REFERENCES users (id),
    checker_id       BIGINT REFERENCES users (id),
    decision_note    TEXT,
    ledger_entry_id  BIGINT,                                     -- set when POSTED
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_at       TIMESTAMPTZ,
    posted_at        TIMESTAMPTZ,
    -- the database backs the domain rule up: nobody checks their own adjustment
    CHECK (checker_id IS NULL OR checker_id <> maker_id)
);

-- One live adjustment per break at a time.
CREATE UNIQUE INDEX uq_adjustments_live ON adjustments (break_id) WHERE status IN ('PROPOSED', 'APPROVED');
CREATE INDEX idx_adjustments_status ON adjustments (status);
