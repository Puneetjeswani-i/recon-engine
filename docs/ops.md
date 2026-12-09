# Operations notes

## Rebuilding recon's copy of the ledger (`ledger_txns`)

`ledger_txns` and `ledger_reversals` in recon-service are a **projection** of the `ledger.entries` topic: nothing
in them is original data. When a migration adds a column that comes from the events (e.g. V8 `merchant_id`),
existing rows stay NULL until the projection is rebuilt by replaying the topic:

1. Stop recon-service (a running consumer would hold the group).
2. Empty the projection. Recon runs keep their results, but MATCHED rows point at entry ids, which come back
   unchanged after the replay:
   ```sql
   TRUNCATE ledger_txns, ledger_reversals;
   ```
3. Rewind the consumer group to the start of the topic:
   ```bash
   docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
     --group recon-service --topic ledger.entries --reset-offsets --to-earliest --execute
   ```
4. Start recon-service. Consumer lag goes to 0 when the replay is done.

The replay is safe to repeat: inserts are idempotent on `event_id` / `entry_id`.
This only works while the topic still holds every event (retention). If it doesn't, the ledger service would have
to re-publish its history, which it can't yet.
