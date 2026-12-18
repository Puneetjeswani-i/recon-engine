package com.recon.recon.adjustments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Propose → four eyes → post, through the API. The ledger is a mock: we check what it's asked to do. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AdjustmentFlowTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final AtomicLong ENTRY_IDS = new AtomicLong(1);
    static final AtomicInteger DAYS = new AtomicInteger();

    @MockitoBean
    LedgerClient ledger;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ReconRunService runs;

    @Autowired
    UserRepository users;

    @Autowired
    AdjustmentPoster poster;

    long alice;   // maker
    long bob;     // checker
    long carol;   // maker AND checker

    @BeforeEach
    void people() {
        alice = user(Role.OPS_MAKER);
        bob = user(Role.OPS_CHECKER);
        carol = user(Role.OPS_MAKER, Role.OPS_CHECKER);
        reset(ledger);
        when(ledger.post(any())).thenReturn(5_000L);
    }

    long user(Role... roles) {
        return users.create("u" + UUID.randomUUID().toString().substring(0, 8), "x", EnumSet.copyOf(List.of(roles))).id();
    }

    /** A day with one payment the bank never paid → one UNMATCHED_INTERNAL break; returns its id. */
    long unpaidBreak(long amount) {
        LocalDate day = LocalDate.of(2033, 1, 1).plusDays(DAYS.getAndIncrement() * 10L);
        String pay = "pay_" + UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date)
                        VALUES (:id, :ev, :p, 'CAPTURE', :a, 'INR', :d)""")
                .param("id", ENTRY_IDS.getAndIncrement()).param("ev", UUID.randomUUID()).param("p", pay)
                .param("a", amount).param("d", day).update();
        runs.run(day, day);
        return jdbc.sql("SELECT id FROM breaks WHERE payment_id = :p").param("p", pay).query(Long.class).single();
    }

    MvcTestResult propose(long breakId, long asUser, Role role) {
        return mvc.post().with(Auth.as(asUser, role)).uri("/breaks/{id}/adjustments", breakId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"bank confirmed: never paying\"}").exchange();
    }

    MvcTestResult decide(long adjustmentId, String what, long asUser, Role role) {
        return mvc.post().with(Auth.as(asUser, role)).uri("/adjustments/{id}/" + what, adjustmentId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"checked the bank statement\"}").exchange();
    }

    long proposedBy(long maker, long breakId) {
        MvcTestResult r = propose(breakId, maker, Role.OPS_MAKER);
        assertThat(r).hasStatus(HttpStatus.CREATED);
        return jdbc.sql("SELECT id FROM adjustments WHERE break_id = :b ORDER BY id DESC LIMIT 1").param("b", breakId).query(Long.class).single();
    }

    String status(String table, long id) {
        return jdbc.sql("SELECT status FROM " + table + " WHERE id = :id").param("id", id).query(String.class).single();
    }

    List<String> history(String entity, long id) {
        return jdbc.sql("SELECT action || ' by ' || actor FROM audit_log WHERE entity = :e AND entity_id = :id ORDER BY id")
                .param("e", entity).param("id", id).query(String.class).list();
    }

    // ---- the happy path ----

    @Test
    void aMakerProposesTheFixedAdjustmentForTheBreak() {
        long b = unpaidBreak(12_345);

        MvcTestResult r = propose(b, alice, Role.OPS_MAKER);

        assertThat(r).hasStatus(HttpStatus.CREATED);
        assertThat(r).bodyJson().extractingPath("$.type").isEqualTo("WRITE_OFF");
        assertThat(r).bodyJson().extractingPath("$.amount").isEqualTo(12_345);       // the break's, not typed in
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("PROPOSED");
        assertThat(r).bodyJson().extractingPath("$.makerId").isEqualTo((int) alice);
        assertThat(status("breaks", b)).isEqualTo("PENDING_APPROVAL");
        verify(ledger, never()).post(any());                                       // nothing moves yet
    }

    @Test
    void aDifferentCheckerApprovesAndItIsPostedToTheLedger() {
        long b = unpaidBreak(50_000);
        long adj = proposedBy(alice, b);

        MvcTestResult r = decide(adj, "approve", bob, Role.OPS_CHECKER);

        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("POSTED");
        assertThat(r).bodyJson().extractingPath("$.checkerId").isEqualTo((int) bob);
        assertThat(r).bodyJson().extractingPath("$.ledgerEntryId").isEqualTo(5_000);
        var sent = ArgumentCaptor.forClass(Adjustment.class);
        verify(ledger, times(1)).post(sent.capture());
        assertThat(sent.getValue().id()).isEqualTo(adj);
        assertThat(sent.getValue().amount()).isEqualTo(50_000);
        assertThat(status("breaks", b)).isEqualTo("RESOLVED");
        assertThat(history("adjustment", adj)).containsExactly(
                "ADJUSTMENT_PROPOSED by user" + alice, "ADJUSTMENT_APPROVED by user" + bob, "ADJUSTMENT_POSTED by system:ledger");
        assertThat(history("break", b)).last().isEqualTo("BREAK_RESOLVED by system:ledger");
    }

    // ---- four eyes ----

    @Test
    void someoneWithBothRolesStillCantApproveTheirOwnAdjustment() {
        long b = unpaidBreak(50_000);
        long adj = proposedBy(carol, b);

        MvcTestResult r = decide(adj, "approve", carol, Role.OPS_CHECKER);

        assertThat(r).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(r).bodyJson().extractingPath("$.title").isEqualTo("Four-eyes rule");
        assertThat(status("adjustments", adj)).isEqualTo("PROPOSED");
        verify(ledger, never()).post(any());
        assertThat(history("adjustment", adj)).containsExactly("ADJUSTMENT_PROPOSED by user" + carol);
    }

    @Test
    void norRejectIt() {
        long b = unpaidBreak(50_000);
        long adj = proposedBy(carol, b);

        assertThat(decide(adj, "reject", carol, Role.OPS_CHECKER)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(status("adjustments", adj)).isEqualTo("PROPOSED");
    }

    @Test
    void theDatabaseRefusesASelfApprovalEvenIfTheCodeWereBypassed() {
        long b = unpaidBreak(50_000);
        long adj = proposedBy(carol, b);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                jdbc.sql("UPDATE adjustments SET status = 'APPROVED', checker_id = maker_id WHERE id = :id").param("id", adj).update())
                .hasMessageContaining("adjustments_check");
    }

    @Test
    void aDecidedAdjustmentCantBeDecidedAgain() {
        long b = unpaidBreak(50_000);
        long adj = proposedBy(alice, b);
        assertThat(decide(adj, "approve", bob, Role.OPS_CHECKER)).hasStatusOk();

        assertThat(decide(adj, "approve", carol, Role.OPS_CHECKER)).hasStatus(HttpStatus.CONFLICT);
        assertThat(decide(adj, "reject", carol, Role.OPS_CHECKER)).hasStatus(HttpStatus.CONFLICT);
        verify(ledger, times(1)).post(any());
    }

    // ---- reject, and one at a time ----

    @Test
    void aRejectedProposalSendsTheBreakBackAndANewOneCanBeMade() {
        long b = unpaidBreak(50_000);
        long first = proposedBy(alice, b);

        assertThat(decide(first, "reject", bob, Role.OPS_CHECKER)).hasStatusOk().bodyJson()
                .extractingPath("$.status").isEqualTo("REJECTED");
        assertThat(status("breaks", b)).isEqualTo("OPEN");

        long second = proposedBy(alice, b);
        assertThat(second).isNotEqualTo(first);
        verify(ledger, never()).post(any());
    }

    @Test
    void adjustmentsCanBeListedForOneBreak() {
        long b = unpaidBreak(50_000);
        long other = unpaidBreak(70_000);
        long first = proposedBy(alice, b);
        decide(first, "reject", bob, Role.OPS_CHECKER);
        long second = proposedBy(alice, b);
        proposedBy(alice, other);

        assertThat(mvc.get().with(Auth.as(bob, Role.OPS_CHECKER)).uri("/adjustments?breakId={b}", b)).hasStatusOk()
                .bodyJson().extractingPath("$[*].id").asArray().containsExactly((int) first, (int) second);
    }

    @Test
    void onlyOneLiveProposalPerBreak() {
        long b = unpaidBreak(50_000);
        proposedBy(alice, b);

        assertThat(propose(b, carol, Role.OPS_MAKER)).hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void aRejectionNeedsANote() {
        long b = unpaidBreak(50_000);
        long adj = proposedBy(alice, b);

        assertThat(mvc.post().with(Auth.as(bob, Role.OPS_CHECKER)).uri("/adjustments/{id}/reject", adj)).hasStatus(HttpStatus.BAD_REQUEST);
    }

    // ---- the ledger is down ----

    @Test
    void ifTheLedgerIsDownItStaysApprovedAndTheRetryPostsItOnce() {
        long b = unpaidBreak(50_000);
        long adj = proposedBy(alice, b);
        when(ledger.post(any())).thenThrow(new org.springframework.web.client.ResourceAccessException("connection refused"))
                .thenReturn(5_001L);

        MvcTestResult r = decide(adj, "approve", bob, Role.OPS_CHECKER);

        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("APPROVED");
        assertThat(status("breaks", b)).isEqualTo("PENDING_APPROVAL");
        assertThat(history("adjustment", adj)).last().isEqualTo("ADJUSTMENT_POST_FAILED by system:ledger");

        poster.retryWaiting();                                   // the scheduler, a bit later

        assertThat(status("adjustments", adj)).isEqualTo("POSTED");
        assertThat(status("breaks", b)).isEqualTo("RESOLVED");
        poster.retryWaiting();                                   // nothing left to do
        verify(ledger, times(2)).post(any());                    // one failed try, one success: never a double post
    }

    // ---- a break that fixes itself ----

    @Test
    void aRunThatResolvesTheBreakCancelsAPendingProposal() {
        long b = unpaidBreak(50_000);
        long adj = proposedBy(alice, b);
        lateBankLineFor(b);

        rerunFor(b);

        assertThat(status("breaks", b)).isEqualTo("AUTO_RESOLVED");
        assertThat(status("adjustments", adj)).isEqualTo("CANCELLED");
        assertThat(decide(adj, "approve", bob, Role.OPS_CHECKER)).hasStatus(HttpStatus.CONFLICT);   // too late to approve
        verify(ledger, never()).post(any());
    }

    @Test
    void aRunLeavesABreakAloneWhileItsApprovedAdjustmentIsOnItsWay() {
        long b = unpaidBreak(50_000);
        long adj = proposedBy(alice, b);
        when(ledger.post(any())).thenThrow(new org.springframework.web.client.ResourceAccessException("down"));
        decide(adj, "approve", bob, Role.OPS_CHECKER);
        lateBankLineFor(b);

        rerunFor(b);

        assertThat(status("breaks", b)).isEqualTo("PENDING_APPROVAL");
        assertThat(status("adjustments", adj)).isEqualTo("APPROVED");
    }

    void lateBankLineFor(long breakId) {
        var row = jdbc.sql("SELECT payment_id, amount, txn_date FROM breaks WHERE id = :id").param("id", breakId)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getLong(2), rs.getObject(3, LocalDate.class)}).single();
        long file = jdbc.sql("INSERT INTO settlement_files (file_name, sha256, data_lines, status) VALUES ('late.csv', :sha, 1, 'COMPLETED') RETURNING id")
                .param("sha", (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "")).query(Long.class).single();
        jdbc.sql("""
                        INSERT INTO settlement_lines (file_id, line_number, raw, settlement_date, utr, bank_ref, payment_id,
                                                      txn_date, type, gross, fee, gst, net)
                        VALUES (:f, 2, 'raw', :sd, 'HDFCN0000000000001', 'HDFC/000000/X', :p, :d, 'SALE', :g, 0, 0, :g)""")
                .param("f", file).param("sd", ((LocalDate) row[2]).plusDays(2)).param("p", row[0]).param("d", row[2])
                .param("g", row[1]).update();
    }

    void rerunFor(long breakId) {
        LocalDate day = jdbc.sql("SELECT txn_date FROM breaks WHERE id = :id").param("id", breakId).query(LocalDate.class).single();
        runs.run(day, day);
    }
}
