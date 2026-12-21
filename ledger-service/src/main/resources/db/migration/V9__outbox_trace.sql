-- M11: the outbox poller sends later, on its own thread, so the trace of the request that wrote the row is gone
-- by then. Save the trace's W3C "traceparent" (00-<trace id>-<span id>-01) with the row; the poller restores it,
-- and the Kafka message, and recon's handling of it, join the original trace.
ALTER TABLE outbox ADD COLUMN traceparent TEXT;     -- NULL for rows written outside any trace
