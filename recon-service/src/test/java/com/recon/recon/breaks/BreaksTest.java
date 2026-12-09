package com.recon.recon.breaks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.recon.recon.matching.ReconRunService;
import com.recon.recon.security.Auth;
import com.recon.recon.security.Role;
import com.recon.recon.security.UserRepository;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Breaks across runs (open, keep, auto-resolve), the queue API, and the append-only audit log. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class BreaksTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final AtomicLong ENTRY_IDS = new AtomicLong(1);
    static final AtomicInteger DAYS = new AtomicInteger();
    final AtomicInteger lineNumbers = new AtomicInteger(2);

    @Autowired
    ReconRunService runs;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    UserRepository users;

    static LocalDate freshDay() {
        return LocalDate.of(2032, 1, 1).plusDays(DAYS.getAndIncrement() * 10L);
    }

    long ours(String payment, long amount, LocalDate day) {
        long id = ENTRY_IDS.getAndIncrement();
        jdbc.sql("""
                        INSERT INTO ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date)
                        VALUES (:id, :ev, :p, 'CAPTURE', :a, 'INR', :d)""")
                .param("id", id).param("ev", UUID.randomUUID()).param("p", payment).param("a", amount).param("d", day).update();
        return id;
    }

    long file() {
        return jdbc.sql("INSERT INTO settlement_files (file_name, sha256, data_lines, status) VALUES ('t.csv', :sha, 0, 'COMPLETED') RETURNING id")
                .param("sha", (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "")).query(Long.class).single();
    }

    long theirs(long fileId, String payment, long gross, LocalDate day) {
        return jdbc.sql("""
                        INSERT INTO settlement_lines (file_id, line_number, raw, settlement_date, utr, bank_ref, payment_id,
                                                      txn_date, type, gross, fee, gst, net)
                        VALUES (:f, :n, 'raw', :sd, 'HDFCN0000000000001', 'HDFC/000000/X', :p, :d, 'SALE', :g, 0, 0, :g)
                        RETURNING id""")
                .param("f", fileId).param("n", lineNumbers.getAndIncrement()).param("sd", day.plusDays(1))
                .param("p", payment).param("d", day).param("g", gross).query(Long.class).single();
    }

    List<String> breaksOn(LocalDate day) {
        return jdbc.sql("SELECT kind || ':' || COALESCE(payment_id, '?') || ':' || status FROM breaks WHERE txn_date = :d ORDER BY id")
                .param("d", day).query(String.class).list();
    }

    long breakOf(String payment) {
        return jdbc.sql("SELECT id FROM breaks WHERE payment_id = :p ORDER BY id DESC LIMIT 1").param("p", payment).query(Long.class).single();
    }

    List<String> auditOf(long breakId) {
        return jdbc.sql("SELECT action || ' by ' || actor FROM audit_log WHERE entity = 'break' AND entity_id = :id ORDER BY id")
                .param("id", breakId).query(String.class).list();
    }

    long user(Role... roles) {
        return users.create("u" + UUID.randomUUID().toString().substring(0, 8), "x", EnumSet.copyOf(List.of(roles))).id();
    }

    // ---- breaks and runs ----

    @Test
    void aRunOpensOneBreakPerUnmatchedItem() {
        LocalDate day = freshDay();
        long f = file();
        ours("pay_a1", 1_000, day);                         // matched: no break
        theirs(f, "pay_a1", 1_000, day);
        ours("pay_a2", 2_000, day);                         // bank never paid
        theirs(f, "pay_a3", 3_000, day);                    // we never booked
        theirs(f, "pay_a1", 1_000, day);                    // sent twice

        long run = runs.run(day, day);

        assertThat(breaksOn(day)).containsExactlyInAnyOrder(
                "UNMATCHED_INTERNAL:pay_a2:OPEN", "UNMATCHED_BANK:pay_a3:OPEN", "DUPLICATE:pay_a1:OPEN");
        assertThat(auditOf(breakOf("pay_a2"))).containsExactly("BREAK_OPENED by system:run-" + run);
    }

    @Test
    void reRunningKeepsTheSameBreakInsteadOfOpeningAnother() {
        LocalDate day = freshDay();
        ours("pay_b1", 2_000, day);

        long first = runs.run(day, day);
        long second = runs.run(day, day);

        assertThat(breaksOn(day)).containsExactly("UNMATCHED_INTERNAL:pay_b1:OPEN");
        var b = jdbc.sql("SELECT opened_by_run || '/' || last_seen_run FROM breaks WHERE payment_id = 'pay_b1'").query(String.class).single();
        assertThat(b).isEqualTo(first + "/" + second);
    }

    @Test
    void aLaterMatchAutoResolvesTheBreak() {
        LocalDate day = freshDay();
        ours("pay_c1", 5_000, day);
        runs.run(day, day);
        long id = breakOf("pay_c1");
        long laterFile = file();                            // the bank's late file
        theirs(laterFile, "pay_c1", 5_000, day);

        long later = runs.run(day, day);

        assertThat(breaksOn(day)).containsExactly("UNMATCHED_INTERNAL:pay_c1:AUTO_RESOLVED");
        assertThat(jdbc.sql("SELECT details->>'reason' FROM audit_log WHERE entity_id = :id AND action = 'BREAK_AUTO_RESOLVED'")
                .param("id", id).query(String.class).single()).isEqualTo("matched");
        assertThat(auditOf(id)).last().isEqualTo("BREAK_AUTO_RESOLVED by system:run-" + later);
    }

    @Test
    void aReversedEntryIsNoLongerABreak() {
        LocalDate day = freshDay();
        long entry = ours("pay_d1", 5_000, day);
        runs.run(day, day);
        jdbc.sql("INSERT INTO ledger_reversals (reversed_entry_id, reversal_entry_id) VALUES (:e, :r)")
                .param("e", entry).param("r", ENTRY_IDS.getAndIncrement()).update();

        runs.run(day, day);

        assertThat(breaksOn(day)).containsExactly("UNMATCHED_INTERNAL:pay_d1:AUTO_RESOLVED");
        assertThat(jdbc.sql("SELECT details->>'reason' FROM audit_log WHERE entity_id = :id AND action = 'BREAK_AUTO_RESOLVED'")
                .param("id", breakOf("pay_d1")).query(String.class).single()).isEqualTo("no longer reported");
    }

    @Test
    void aRunOnlyResolvesBreaksInItsOwnPeriod() {
        LocalDate day = freshDay();
        ours("pay_e1", 1_000, day);
        runs.run(day, day);

        runs.run(day.plusDays(3), day.plusDays(3));        // another period: knows nothing about pay_e1

        assertThat(breaksOn(day)).containsExactly("UNMATCHED_INTERNAL:pay_e1:OPEN");
    }

    @Test
    void anItemCanBreakAgainAfterItWasResolved() {
        LocalDate day = freshDay();
        long f = file();
        ours("pay_f1", 1_000, day);
        runs.run(day, day);                                 // break 1
        long line = theirs(f, "pay_f1", 1_000, day);
        runs.run(day, day);                                 // matched → resolved
        jdbc.sql("UPDATE settlement_files SET status = 'FAILED' WHERE id = :f").param("f", f).update();

        runs.run(day, day);                                 // the file is void: unmatched again → a NEW break

        assertThat(breaksOn(day)).containsExactly("UNMATCHED_INTERNAL:pay_f1:AUTO_RESOLVED", "UNMATCHED_INTERNAL:pay_f1:OPEN");
    }

    // ---- the queue API ----

    @Test
    void assignMovesAnOpenBreakToInProgressAndIsAudited() {
        LocalDate day = freshDay();
        ours("pay_g1", 1_000, day);
        runs.run(day, day);
        long id = breakOf("pay_g1");
        long alice = user(Role.OPS_MAKER);
        long bob = user(Role.OPS_CHECKER);

        var r = mvc.post().with(Auth.as(alice, Role.OPS_MAKER)).uri("/breaks/{id}/assign", id)
                .contentType(MediaType.APPLICATION_JSON).content("{\"assigneeId\":" + bob + "}").exchange();

        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("IN_PROGRESS");
        assertThat(r).bodyJson().extractingPath("$.assigneeId").isEqualTo((int) bob);
        assertThat(auditOf(id)).last().isEqualTo("BREAK_ASSIGNED by user" + alice);
        assertThat(jdbc.sql("SELECT actor_id FROM audit_log WHERE entity_id = :id AND action = 'BREAK_ASSIGNED'")
                .param("id", id).query(Long.class).single()).as("the id from the token, not a name").isEqualTo(alice);
    }

    @Test
    void takingABreakYourselfAndFilteringByMe() {
        LocalDate day = freshDay();
        ours("pay_h1", 1_000, day);
        ours("pay_h2", 2_000, day);
        runs.run(day, day);
        long carol = user(Role.OPS_MAKER, Role.OPS_CHECKER);

        assertThat(mvc.post().with(Auth.as(carol, Role.OPS_MAKER)).uri("/breaks/{id}/assign", breakOf("pay_h2"))).hasStatusOk();

        assertThat(mvc.get().with(Auth.as(carol, Role.OPS_CHECKER)).uri("/breaks?assignee=me")).hasStatusOk()
                .bodyJson().extractingPath("$[*].paymentId").asArray().containsExactly("pay_h2");
        assertThat(mvc.get().with(Auth.as(carol, Role.OPS_CHECKER)).uri("/breaks?status=OPEN&kind=UNMATCHED_INTERNAL&limit=500"))
                .hasStatusOk().bodyJson().extractingPath("$[*].paymentId").asArray().contains("pay_h1").doesNotContain("pay_h2");
    }

    @Test
    void aBreakCanOnlyBeGivenToSomeoneWhoWorksBreaks() {
        LocalDate day = freshDay();
        ours("pay_i1", 1_000, day);
        runs.run(day, day);
        long admin = user(Role.ADMIN);
        long alice = user(Role.OPS_MAKER);

        assertThat(mvc.post().with(Auth.as(alice, Role.OPS_MAKER)).uri("/breaks/{id}/assign", breakOf("pay_i1"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"assigneeId\":" + admin + "}")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void aResolvedBreakCantBeAssigned() {
        LocalDate day = freshDay();
        ours("pay_j1", 1_000, day);
        runs.run(day, day);
        long id = breakOf("pay_j1");
        theirs(file(), "pay_j1", 1_000, day);
        runs.run(day, day);
        long alice = user(Role.OPS_MAKER);

        assertThat(mvc.post().with(Auth.as(alice, Role.OPS_MAKER)).uri("/breaks/{id}/assign", id)).hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void commentsShowUpWithTheBreakAndItsHistory() {
        LocalDate day = freshDay();
        ours("pay_k1", 1_000, day);
        runs.run(day, day);
        long id = breakOf("pay_k1");
        long bob = user(Role.OPS_CHECKER);

        assertThat(mvc.post().with(Auth.as(bob, Role.OPS_CHECKER)).uri("/breaks/{id}/comments", id)
                .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"bank says: tomorrow's file\"}"))
                .hasStatus(HttpStatus.CREATED);

        var detail = mvc.get().with(Auth.as(bob, Role.OPS_CHECKER)).uri("/breaks/{id}", id).exchange();
        assertThat(detail).hasStatusOk();
        assertThat(detail).bodyJson().extractingPath("$.comments[0].body").isEqualTo("bank says: tomorrow's file");
        assertThat(detail).bodyJson().extractingPath("$.history[*].action").asArray().containsExactly("BREAK_OPENED", "BREAK_COMMENTED");
    }

    @Test
    void badInputIs400AndUnknownBreakIs404() {
        long bob = user(Role.OPS_CHECKER);
        assertThat(mvc.get().with(Auth.as(bob, Role.OPS_CHECKER)).uri("/breaks?status=WHATEVER")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.get().with(Auth.as(bob, Role.OPS_CHECKER)).uri("/breaks/999999")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.post().with(Auth.as(bob, Role.OPS_CHECKER)).uri("/breaks/999999/comments")
                .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"\"}")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    // ---- the audit log can't be rewritten ----

    @Test
    void theAuditLogRefusesUpdateDeleteAndTruncateEvenFromTheService() {
        LocalDate day = freshDay();
        ours("pay_z1", 1_000, day);
        runs.run(day, day);
        long id = breakOf("pay_z1");

        assertThatThrownBy(() -> jdbc.sql("UPDATE audit_log SET actor = 'nobody' WHERE entity_id = :id").param("id", id).update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log WHERE entity_id = :id").param("id", id).update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE audit_log").update())
                .hasMessageContaining("append-only");
        assertThat(auditOf(id)).hasSize(1);
    }
}
