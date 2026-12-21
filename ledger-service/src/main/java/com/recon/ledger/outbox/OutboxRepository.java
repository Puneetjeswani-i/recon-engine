package com.recon.ledger.outbox;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OutboxRepository {

    private final JdbcClient jdbc;

    public OutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID eventId, String topic, String key, String payload) {
        jdbc.sql("""
                        INSERT INTO outbox (event_id, topic, message_key, payload, traceparent)
                        VALUES (:eventId, :topic, :key, :payload, :traceparent)""")
                .param("eventId", eventId)
                .param("topic", topic)
                .param("key", key)
                .param("payload", payload)
                .param("traceparent", TraceCarrier.current())     // the request's trace, resumed when sent
                .update();
    }

    /**
     * Locks and returns up to {@code limit} unsent messages, oldest first.
     *
     * <p>{@code FOR UPDATE} locks the rows until this transaction ends. {@code SKIP LOCKED} makes another
     * poller (a second ledger instance) skip rows that are already locked instead of waiting for them,
     * so two pollers take DIFFERENT rows and never send the same message at the same time.
     */
    public List<OutboxMessage> claimUnsent(int limit) {
        return jdbc.sql("""
                        SELECT id, event_id, topic, message_key, payload, traceparent
                        FROM outbox
                        WHERE sent_at IS NULL
                        ORDER BY id
                        LIMIT :limit
                        FOR UPDATE SKIP LOCKED""")
                .param("limit", limit)
                .query((rs, n) -> new OutboxMessage(rs.getLong(1), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)))
                .list();
    }

    public void markSent(List<Long> ids) {
        jdbc.sql("UPDATE outbox SET sent_at = now() WHERE id IN (:ids)")
                .param("ids", ids)
                .update();
    }
}
