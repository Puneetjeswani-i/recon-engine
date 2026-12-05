-- V3: idempotency keys. A retried request with the same key must not move money twice.
--
-- How it is used (all inside the SAME transaction as the journal entry):
--   1. INSERT the key. The primary key makes Postgres allow exactly one row per (scope, key).
--      If another transaction is still working on the same key, this INSERT WAITS for it to finish.
--   2. Do the work (post the entry).
--   3. Store the response on this row.
--   4. COMMIT: key, entry and response become visible together, or (on any error) none of them do.
-- A retry finds the committed row and gets the stored response back, without posting again.
CREATE TABLE idempotency_keys (
    scope            TEXT        NOT NULL,  -- which operation, e.g. 'POST /entries'
    idempotency_key  TEXT        NOT NULL,  -- chosen by the client, e.g. a UUID
    request_hash     TEXT        NOT NULL,  -- SHA-256 of the request body: same key + different body = client bug
    response_status  INT,                   -- filled in step 3 (same transaction, so never NULL once committed)
    response_body    TEXT,                  -- stored as TEXT so the replay is byte-for-byte identical
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (scope, idempotency_key)
);
