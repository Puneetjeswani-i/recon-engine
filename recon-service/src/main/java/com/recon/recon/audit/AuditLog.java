package com.recon.recon.audit;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Append-only record of every action. Writes are {@code MANDATORY}: they must join the caller's transaction, so
 * an action and its audit row commit together or not at all (no action without a record, no record of an action
 * that rolled back). The database itself refuses UPDATE / DELETE / TRUNCATE (trigger in V10).
 */
@Repository
public class AuditLog {

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate batch;
    private final JsonMapper json;

    public AuditLog(JdbcClient jdbc, NamedParameterJdbcTemplate batch, JsonMapper json) {
        this.jdbc = jdbc;
        this.batch = batch;
        this.json = json;
    }

    public record Entry(long id, Instant at, Long actorId, String actor, String action, String entity, long entityId,
                        String details) {
    }

    public record Item(long entityId, Map<String, Object> details) {
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Actor actor, String action, String entity, long entityId, Map<String, Object> details) {
        recordAll(actor, action, entity, List.of(new Item(entityId, details)));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordAll(Actor actor, String action, String entity, List<Item> items) {
        if (items.isEmpty()) {
            return;
        }
        batch.batchUpdate("""
                        INSERT INTO audit_log (actor_id, actor, action, entity, entity_id, details)
                        VALUES (:actorId, :actor, :action, :entity, :entityId, CAST(:details AS jsonb))""",
                items.stream().map(i -> new MapSqlParameterSource()
                        .addValue("actorId", actor.userId()).addValue("actor", actor.label())
                        .addValue("action", action).addValue("entity", entity).addValue("entityId", i.entityId())
                        .addValue("details", json.writeValueAsString(i.details())))
                        .toArray(MapSqlParameterSource[]::new));
    }

    public List<Entry> history(String entity, long entityId) {
        return jdbc.sql("""
                        SELECT id, at, actor_id, actor, action, entity, entity_id, details::text
                        FROM audit_log WHERE entity = :e AND entity_id = :id ORDER BY id""")
                .param("e", entity).param("id", entityId)
                .query((rs, n) -> new Entry(rs.getLong(1), rs.getTimestamp(2).toInstant(), (Long) rs.getObject(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(7), rs.getString(8)))
                .list();
    }
}
