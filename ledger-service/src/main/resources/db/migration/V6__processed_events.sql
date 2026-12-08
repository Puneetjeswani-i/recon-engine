-- M4: idempotent consumer. Kafka delivers at least once, so the same event can arrive twice.
-- The handler claims the event_id here IN THE SAME TRANSACTION as the journal entry it posts:
-- both commit together or neither does. A second delivery finds the row and is skipped.
CREATE TABLE processed_events (
    event_id      UUID        PRIMARY KEY,
    event_type    TEXT        NOT NULL,
    payment_id    TEXT        NOT NULL,
    entry_id      BIGINT      REFERENCES journal_entries (id),   -- the entry this event produced
    processed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_processed_events_payment ON processed_events (payment_id);
