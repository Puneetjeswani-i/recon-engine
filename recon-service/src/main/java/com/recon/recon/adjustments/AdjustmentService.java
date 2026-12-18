package com.recon.recon.adjustments;

import com.recon.recon.audit.Actor;
import com.recon.recon.audit.AuditLog;
import com.recon.recon.breaks.BreakConflictException;
import com.recon.recon.breaks.BreakService;
import com.recon.recon.security.CurrentUser;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Propose → decide (four eyes) → post. Each step is its own transaction with its audit rows; posting is done by
 * {@link AdjustmentPoster} AFTER the approval committed, because an HTTP call must not hold a database transaction.
 */
@Service
public class AdjustmentService {

    public static final String ENTITY = "adjustment";

    private final JdbcClient jdbc;
    private final BreakService breaks;
    private final AuditLog audit;

    public AdjustmentService(JdbcClient jdbc, BreakService breaks, AuditLog audit) {
        this.jdbc = jdbc;
        this.breaks = breaks;
        this.audit = audit;
    }

    /** Maker: propose the fixed adjustment for this break's kind, for the break's amount. */
    @Transactional
    public Adjustment propose(long breakId, String reason, CurrentUser maker) {
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new IllegalArgumentException("reason must be 1-500 characters");
        }
        var b = breaks.lockActive(breakId);
        if (b.status().equals("PENDING_APPROVAL")) {
            throw new BreakConflictException("break " + breakId + " already has an adjustment waiting for a checker");
        }
        var type = AdjustmentType.forBreakKind(b.kind());
        long id = jdbc.sql("""
                        INSERT INTO adjustments (break_id, type, amount, reason, status, maker_id)
                        VALUES (:b, :t, :a, :r, 'PROPOSED', :m) RETURNING id""")
                .param("b", breakId).param("t", type.name()).param("a", b.amount()).param("r", reason.strip())
                .param("m", maker.id()).query(Long.class).single();
        jdbc.sql("UPDATE breaks SET status = 'PENDING_APPROVAL', updated_at = now() WHERE id = :b").param("b", breakId).update();
        audit.record(Actor.user(maker), "ADJUSTMENT_PROPOSED", ENTITY, id, Map.of("breakId", breakId, "type", type.name(), "amount", b.amount()));
        audit.record(Actor.user(maker), "BREAK_ADJUSTMENT_PROPOSED", BreakService.ENTITY, breakId, Map.of("adjustmentId", id));
        return get(id);
    }

    /** Checker: approve. The four-eyes rule is checked on the locked row. Posting happens after commit. */
    @Transactional
    public Adjustment approve(long id, String note, CurrentUser checker) {
        Adjustment a = lock(id);
        a.checkCanBeDecidedBy(checker.id());
        jdbc.sql("""
                        UPDATE adjustments SET status = 'APPROVED', checker_id = :c, decision_note = :n, decided_at = now()
                        WHERE id = :id""")
                .param("c", checker.id()).param("n", note).param("id", id).update();
        audit.record(Actor.user(checker), "ADJUSTMENT_APPROVED", ENTITY, id, Map.of("breakId", a.breakId()));
        return get(id);
    }

    /** Checker: reject. The break goes back to being worked (IN_PROGRESS if someone has it, else OPEN). */
    @Transactional
    public Adjustment reject(long id, String note, CurrentUser checker) {
        if (note == null || note.isBlank()) {
            throw new IllegalArgumentException("a rejection needs a note for the maker");
        }
        Adjustment a = lock(id);
        a.checkCanBeDecidedBy(checker.id());
        jdbc.sql("""
                        UPDATE adjustments SET status = 'REJECTED', checker_id = :c, decision_note = :n, decided_at = now()
                        WHERE id = :id""")
                .param("c", checker.id()).param("n", note.strip()).param("id", id).update();
        jdbc.sql("""
                        UPDATE breaks SET updated_at = now(),
                               status = CASE WHEN assignee_id IS NULL THEN 'OPEN' ELSE 'IN_PROGRESS' END
                        WHERE id = :b""").param("b", a.breakId()).update();
        audit.record(Actor.user(checker), "ADJUSTMENT_REJECTED", ENTITY, id, Map.of("breakId", a.breakId()));
        audit.record(Actor.user(checker), "BREAK_ADJUSTMENT_REJECTED", BreakService.ENTITY, a.breakId(), Map.of("adjustmentId", id));
        return get(id);
    }

    /** After the ledger confirmed: POSTED, and the break is RESOLVED. A second confirmation changes nothing. */
    @Transactional
    public void markPosted(long id, long ledgerEntryId) {
        var breakId = jdbc.sql("""
                        UPDATE adjustments SET status = 'POSTED', ledger_entry_id = :e, posted_at = now()
                        WHERE id = :id AND status = 'APPROVED' RETURNING break_id""")
                .param("e", ledgerEntryId).param("id", id).query(Long.class).optional();
        if (breakId.isEmpty()) {
            return;
        }
        jdbc.sql("UPDATE breaks SET status = 'RESOLVED', updated_at = now() WHERE id = :b").param("b", breakId.get()).update();
        Actor system = new Actor(null, "system:ledger");
        audit.record(system, "ADJUSTMENT_POSTED", ENTITY, id, Map.of("ledgerEntryId", ledgerEntryId));
        audit.record(system, "BREAK_RESOLVED", BreakService.ENTITY, breakId.get(), Map.of("adjustmentId", id, "ledgerEntryId", ledgerEntryId));
    }

    @Transactional
    public void recordPostFailure(long id, String error) {
        audit.record(new Actor(null, "system:ledger"), "ADJUSTMENT_POST_FAILED", ENTITY, id,
                Map.of("error", error == null ? "unknown" : error.substring(0, Math.min(error.length(), 300))));
    }

    public Adjustment get(long id) {
        return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(AdjustmentService::map).optional()
                .orElseThrow(() -> new AdjustmentNotFoundException(id));
    }

    public List<Adjustment> list(String status, Long breakId, int limit) {
        return jdbc.sql(SELECT + """

                        WHERE (CAST(:s AS text) IS NULL OR status = CAST(:s AS text))
                          AND (CAST(:b AS bigint) IS NULL OR break_id = CAST(:b AS bigint))
                        ORDER BY id LIMIT :l""")
                .param("s", status).param("b", breakId).param("l", Math.clamp(limit, 1, 500))
                .query(AdjustmentService::map).list();
    }

    /** Approved but not (yet) confirmed by the ledger: the poster retries these. */
    public List<Long> waitingForLedger() {
        return jdbc.sql("SELECT id FROM adjustments WHERE status = 'APPROVED' ORDER BY id").query(Long.class).list();
    }

    private Adjustment lock(long id) {
        return jdbc.sql(SELECT + " WHERE id = :id FOR UPDATE").param("id", id).query(AdjustmentService::map).optional()
                .orElseThrow(() -> new AdjustmentNotFoundException(id));
    }

    static final String SELECT = """
            SELECT id, break_id, type, amount, currency, reason, status, maker_id, checker_id, decision_note,
                   ledger_entry_id, created_at, decided_at, posted_at
            FROM adjustments""";

    static Adjustment map(ResultSet rs, int n) throws SQLException {
        return new Adjustment(rs.getLong(1), rs.getLong(2), AdjustmentType.valueOf(rs.getString(3)), rs.getLong(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getLong(8), (Long) rs.getObject(9), rs.getString(10),
                (Long) rs.getObject(11), rs.getTimestamp(12).toInstant(),
                rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant(),
                rs.getTimestamp(14) == null ? null : rs.getTimestamp(14).toInstant());
    }
}
