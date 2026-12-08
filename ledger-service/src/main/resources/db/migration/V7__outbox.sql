-- M4: transactional outbox. A message for other services is INSERTed here in the same transaction as the
-- journal entry it describes, so "entry committed" and "message will be sent" can never disagree.
-- A poller sends unsent rows to Kafka and stamps sent_at.
CREATE TABLE outbox (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,   -- send order
    event_id     UUID        NOT NULL UNIQUE,
    topic        TEXT        NOT NULL,
    message_key  TEXT        NOT NULL,
    payload      TEXT        NOT NULL,                              -- the JSON, exactly as it will be sent
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at      TIMESTAMPTZ                                         -- NULL = not sent yet
);

-- The poller only ever looks for unsent rows, oldest first; a partial index stays tiny as sent rows pile up.
CREATE INDEX idx_outbox_unsent ON outbox (id) WHERE sent_at IS NULL;
