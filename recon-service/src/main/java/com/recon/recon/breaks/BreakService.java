package com.recon.recon.breaks;

import com.recon.recon.audit.Actor;
import com.recon.recon.audit.AuditLog;
import com.recon.recon.security.CurrentUser;
import com.recon.recon.security.Role;
import com.recon.recon.security.UserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Breaks: one per unmatched item, opened and closed by runs, worked by people. Every change writes an audit row
 * in the same transaction.
 */
@Service
public class BreakService {

    public static final String ENTITY = "break";
    static final String ACTIVE = "('OPEN', 'IN_PROGRESS', 'PENDING_APPROVAL')";
    static final Set<String> STATUSES = Set.of("OPEN", "IN_PROGRESS", "PENDING_APPROVAL", "RESOLVED", "AUTO_RESOLVED");
    static final Set<String> KINDS = Set.of("UNMATCHED_INTERNAL", "UNMATCHED_BANK", "DUPLICATE");

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final UserRepository users;

    public BreakService(JdbcClient jdbc, AuditLog audit, UserRepository users) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.users = users;
    }

    public record Break(long id, String kind, Long entryId, Long settlementLineId, String paymentId, String type,
                        long amount, LocalDate txnDate, String status, Long assigneeId, long openedByRun,
                        long lastSeenRun, Long resolvedByRun, Instant openedAt, Instant updatedAt) {
    }

    public record Comment(long id, long authorId, String author, String body, Instant createdAt) {
    }

    // ---------------------------------------------------------------- runs

    /**
     * Called by a run, inside its transaction. The run is authoritative for its period:
     * <ul>
     *   <li>every non-MATCHED result it owns opens a break, or refreshes the item's active break;</li>
     *   <li>every active break in the period that the run did NOT report is AUTO_RESOLVED: its item matched now,
     *       or is no longer expected (e.g. the entry was reversed).</li>
     * </ul>
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void syncFromRun(long runId, LocalDate from, LocalDate to) {
        var opened = jdbc.sql("""
                        INSERT INTO breaks (kind, entry_id, settlement_line_id, payment_id, type, amount, txn_date,
                                            status, opened_by_run, last_seen_run)
                        SELECT r.outcome, r.entry_id, r.settlement_line_id, r.payment_id, r.type, r.amount,
                               COALESCE(t.txn_date, l.txn_date), 'OPEN', r.run_id, r.run_id
                        FROM match_results r
                        LEFT JOIN ledger_txns t ON t.entry_id = r.entry_id
                        LEFT JOIN settlement_lines l ON l.id = r.settlement_line_id
                        WHERE r.run_id = :run AND r.outcome <> 'MATCHED'
                        ON CONFLICT (kind, COALESCE(entry_id, -1), COALESCE(settlement_line_id, -1))
                            WHERE status IN ('OPEN', 'IN_PROGRESS', 'PENDING_APPROVAL')
                        DO UPDATE SET last_seen_run = EXCLUDED.last_seen_run, updated_at = now()
                        RETURNING id, (xmax = 0) AS inserted, kind""")
                .param("run", runId)
                .query((rs, n) -> rs.getBoolean(2) ? new AuditLog.Item(rs.getLong(1), Map.of("run", runId, "kind", rs.getString(3))) : null)
                .list().stream().filter(java.util.Objects::nonNull).toList();
        audit.recordAll(Actor.run(runId), "BREAK_OPENED", ENTITY, opened);

        // An APPROVED adjustment is already on its way to the ledger: leave that break for the poster to resolve.
        var resolved = jdbc.sql("""
                        UPDATE breaks b SET status = 'AUTO_RESOLVED', resolved_by_run = :run, updated_at = now()
                        WHERE b.status IN %s AND b.txn_date BETWEEN :f AND :t AND b.last_seen_run <> :run
                          AND NOT EXISTS (SELECT 1 FROM adjustments a WHERE a.break_id = b.id AND a.status = 'APPROVED')
                        RETURNING b.id, EXISTS (
                            SELECT 1 FROM match_results m WHERE m.run_id = :run AND m.outcome = 'MATCHED'
                              AND (m.entry_id = b.entry_id OR m.settlement_line_id = b.settlement_line_id))""".formatted(ACTIVE))
                .param("run", runId).param("f", from).param("t", to)
                .query((rs, n) -> new AuditLog.Item(rs.getLong(1),
                        Map.of("run", runId, "reason", rs.getBoolean(2) ? "matched" : "no longer reported")))
                .list();
        audit.recordAll(Actor.run(runId), "BREAK_AUTO_RESOLVED", ENTITY, resolved);

        // A proposal for a break that just fixed itself must never be approved: that would correct the money twice.
        if (!resolved.isEmpty()) {
            var cancelled = jdbc.sql("""
                            UPDATE adjustments SET status = 'CANCELLED', decided_at = now(),
                                   decision_note = 'break auto-resolved by run ' || :run
                            WHERE status = 'PROPOSED' AND break_id IN (:ids) RETURNING id, break_id""")
                    .param("run", runId).param("ids", resolved.stream().map(AuditLog.Item::entityId).toList())
                    .query((rs, n) -> new AuditLog.Item(rs.getLong(1), Map.of("run", runId, "breakId", rs.getLong(2))))
                    .list();
            audit.recordAll(Actor.run(runId), "ADJUSTMENT_CANCELLED", "adjustment", cancelled);
        }
    }

    // ---------------------------------------------------------------- the queue

    /** @param assignee a user id, or null for any */
    public List<Break> list(String status, String kind, Long assignee, int limit) {
        if (status != null && !STATUSES.contains(status)) {
            throw new IllegalArgumentException("status must be one of " + STATUSES);
        }
        if (kind != null && !KINDS.contains(kind)) {
            throw new IllegalArgumentException("kind must be one of " + KINDS);
        }
        return jdbc.sql(SELECT + """

                        WHERE (CAST(:status AS text) IS NULL OR status = CAST(:status AS text))
                          AND (CAST(:kind AS text) IS NULL OR kind = CAST(:kind AS text))
                          AND (CAST(:assignee AS bigint) IS NULL OR assignee_id = CAST(:assignee AS bigint))
                        ORDER BY id LIMIT :limit""")
                .param("status", status).param("kind", kind).param("assignee", assignee)
                .param("limit", Math.clamp(limit, 1, 500))
                .query(BreakService::map).list();
    }

    public Break get(long id) {
        return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(BreakService::map).optional()
                .orElseThrow(() -> new BreakNotFoundException(id));
    }

    public List<Comment> comments(long breakId) {
        return jdbc.sql("""
                        SELECT c.id, c.author_id, u.username, c.body, c.created_at
                        FROM break_comments c JOIN users u ON u.id = c.author_id WHERE c.break_id = :b ORDER BY c.id""")
                .param("b", breakId)
                .query((rs, n) -> new Comment(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant()))
                .list();
    }

    /**
     * Give an active break to someone who can work it (a maker or a checker). An OPEN break becomes IN_PROGRESS.
     *
     * @param assigneeId null = the caller takes it
     */
    @Transactional
    public Break assign(long breakId, Long assigneeId, CurrentUser by) {
        long to = assigneeId == null ? by.id() : assigneeId;
        var assignee = users.findById(to).orElseThrow(() -> new IllegalArgumentException("no user " + to));
        if (!assignee.enabled() || !(assignee.roles().contains(Role.OPS_MAKER) || assignee.roles().contains(Role.OPS_CHECKER))) {
            throw new IllegalArgumentException("user " + to + " can't work breaks (needs OPS_MAKER or OPS_CHECKER)");
        }
        Break before = lockActive(breakId);
        jdbc.sql("""
                        UPDATE breaks SET assignee_id = :to, updated_at = now(),
                               status = CASE status WHEN 'OPEN' THEN 'IN_PROGRESS' ELSE status END
                        WHERE id = :id""")
                .param("to", to).param("id", breakId).update();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("from", before.assigneeId());
        details.put("to", to);
        audit.record(Actor.user(by), "BREAK_ASSIGNED", ENTITY, breakId, details);
        return get(breakId);
    }

    /** Anyone who works breaks may comment, also on a closed break (notes after the fact are useful). */
    @Transactional
    public Comment comment(long breakId, String body, CurrentUser by) {
        if (body == null || body.isBlank() || body.length() > 2000) {
            throw new IllegalArgumentException("comment must be 1-2000 characters");
        }
        get(breakId);
        long id = jdbc.sql("INSERT INTO break_comments (break_id, author_id, body) VALUES (:b, :a, :body) RETURNING id")
                .param("b", breakId).param("a", by.id()).param("body", body.strip()).query(Long.class).single();
        audit.record(Actor.user(by), "BREAK_COMMENTED", ENTITY, breakId, Map.of("commentId", id));
        return comments(breakId).stream().filter(c -> c.id() == id).findFirst().orElseThrow();
    }

    /** Locks the row (FOR UPDATE) so two people changing one break take turns; refuses closed breaks. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Break lockActive(long breakId) {
        Break b = jdbc.sql(SELECT + " WHERE id = :id FOR UPDATE").param("id", breakId).query(BreakService::map)
                .optional().orElseThrow(() -> new BreakNotFoundException(breakId));
        if (!List.of("OPEN", "IN_PROGRESS", "PENDING_APPROVAL").contains(b.status())) {
            throw new BreakConflictException("break " + breakId + " is " + b.status());
        }
        return b;
    }

    static final String SELECT = """
            SELECT id, kind, entry_id, settlement_line_id, payment_id, type, amount, txn_date, status, assignee_id,
                   opened_by_run, last_seen_run, resolved_by_run, opened_at, updated_at
            FROM breaks""";

    static Break map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Break(rs.getLong(1), rs.getString(2), (Long) rs.getObject(3), (Long) rs.getObject(4), rs.getString(5),
                rs.getString(6), rs.getLong(7), rs.getObject(8, LocalDate.class), rs.getString(9), (Long) rs.getObject(10),
                rs.getLong(11), rs.getLong(12), (Long) rs.getObject(13), rs.getTimestamp(14).toInstant(),
                rs.getTimestamp(15).toInstant());
    }
}
