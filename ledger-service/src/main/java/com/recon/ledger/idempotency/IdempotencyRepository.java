package com.recon.ledger.idempotency;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class IdempotencyRepository {

    public record KeyRecord(String requestHash, Integer responseStatus, String responseBody) {
    }

    private final JdbcClient jdbc;

    public IdempotencyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Tries to become the owner of this key. Returns true if we inserted it (go ahead and do the work),
     * false if a row already exists (someone else did, or is doing, the work).
     *
     * <p>If another, still-running transaction inserted the same key, Postgres makes this INSERT wait until
     * that transaction commits (then: conflict, returns false) or rolls back (then: our insert succeeds).
     */
    public boolean tryClaim(String scope, String key, String requestHash) {
        return jdbc.sql("""
                        INSERT INTO idempotency_keys (scope, idempotency_key, request_hash)
                        VALUES (:scope, :key, :hash)
                        ON CONFLICT (scope, idempotency_key) DO NOTHING""")
                .param("scope", scope)
                .param("key", key)
                .param("hash", requestHash)
                .update() == 1;
    }

    public Optional<KeyRecord> find(String scope, String key) {
        return jdbc.sql("""
                        SELECT request_hash, response_status, response_body
                        FROM idempotency_keys WHERE scope = :scope AND idempotency_key = :key""")
                .param("scope", scope)
                .param("key", key)
                .query((rs, n) -> new KeyRecord(
                        rs.getString("request_hash"),
                        (Integer) rs.getObject("response_status"),
                        rs.getString("response_body")))
                .optional();
    }

    public void saveResponse(String scope, String key, StoredResponse response) {
        jdbc.sql("""
                        UPDATE idempotency_keys SET response_status = :status, response_body = :body
                        WHERE scope = :scope AND idempotency_key = :key""")
                .param("status", response.status())
                .param("body", response.body())
                .param("scope", scope)
                .param("key", key)
                .update();
    }
}
