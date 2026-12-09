-- M8: breaks are WORK ITEMS with their own lifecycle, separate from immutable run results.
-- One break per unmatched item (a ledger entry or a bank line). Runs open them, keep them, and auto-resolve them;
-- people assign and comment (and, from step 3, adjust).
CREATE TABLE breaks (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    kind                TEXT   NOT NULL CHECK (kind IN ('UNMATCHED_INTERNAL', 'UNMATCHED_BANK', 'DUPLICATE')),
    entry_id            BIGINT,                                   -- our side (UNMATCHED_INTERNAL)
    settlement_line_id  BIGINT REFERENCES settlement_lines (id),  -- bank side (UNMATCHED_BANK, DUPLICATE)
    payment_id          TEXT,
    type                TEXT   NOT NULL,
    amount              BIGINT NOT NULL,
    txn_date            DATE   NOT NULL,      -- the owning date: decides which runs may open or resolve it
    status              TEXT   NOT NULL CHECK (status IN ('OPEN', 'IN_PROGRESS', 'PENDING_APPROVAL', 'RESOLVED', 'AUTO_RESOLVED')),
    assignee_id         BIGINT REFERENCES users (id),
    opened_by_run       BIGINT NOT NULL REFERENCES recon_runs (id),
    last_seen_run       BIGINT NOT NULL REFERENCES recon_runs (id),
    resolved_by_run     BIGINT REFERENCES recon_runs (id),
    opened_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK ((entry_id IS NULL) <> (settlement_line_id IS NULL))
);

-- At most ONE active break per item; a resolved one may be followed by a new one later.
CREATE UNIQUE INDEX uq_breaks_active_item ON breaks (kind, COALESCE(entry_id, -1), COALESCE(settlement_line_id, -1))
    WHERE status IN ('OPEN', 'IN_PROGRESS', 'PENDING_APPROVAL');
CREATE INDEX idx_breaks_queue ON breaks (status, kind, txn_date);
CREATE INDEX idx_breaks_assignee ON breaks (assignee_id) WHERE assignee_id IS NOT NULL;

CREATE TABLE break_comments (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    break_id    BIGINT NOT NULL REFERENCES breaks (id),
    author_id   BIGINT NOT NULL REFERENCES users (id),
    body        TEXT   NOT NULL CHECK (length(body) BETWEEN 1 AND 2000),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_break_comments ON break_comments (break_id);

-- Who did what, when. APPEND-ONLY: the trigger below rejects every UPDATE, DELETE and TRUNCATE, whoever runs it,
-- so not even a bug or a rogue code path in the service can rewrite history.
CREATE TABLE audit_log (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at           TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    actor_id     BIGINT REFERENCES users (id),       -- null when the system acted (a run)
    actor        TEXT   NOT NULL,                    -- username, or e.g. 'system:run-17'
    action       TEXT   NOT NULL,                    -- BREAK_OPENED, BREAK_ASSIGNED, …
    entity       TEXT   NOT NULL,                    -- 'break', 'adjustment', 'user'
    entity_id    BIGINT NOT NULL,
    details      JSONB  NOT NULL DEFAULT '{}'
);
CREATE INDEX idx_audit_entity ON audit_log (entity, entity_id);

CREATE FUNCTION audit_log_is_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only: % is not allowed', TG_OP;
END;
$$;
CREATE TRIGGER audit_log_no_update_or_delete BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_is_append_only();
CREATE TRIGGER audit_log_no_truncate BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_is_append_only();
