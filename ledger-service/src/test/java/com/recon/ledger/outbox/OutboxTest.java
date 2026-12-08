package com.recon.ledger.outbox;

import static com.recon.ledger.domain.Posting.credit;
import static com.recon.ledger.domain.Posting.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.recon.common.events.EntryPosted;
import com.recon.common.events.Topics;
import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.persistence.LedgerRepository;
import com.recon.ledger.service.LedgerService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** The outbox row is written in the SAME transaction as the entry. Kafka is off: only the table matters here. */
@SpringBootTest
@Testcontainers
class OutboxTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    LedgerService ledger;

    @Autowired
    JdbcClient jdbc;

    @MockitoSpyBean
    LedgerRepository repository;

    private final JsonMapper json = JsonMapper.builder().build();

    String bankCode;
    String merchantCode;
    long bank;
    long merchant;

    @BeforeEach
    void freshAccounts() {
        bankCode = "test_" + UUID.randomUUID();
        merchantCode = "test_" + UUID.randomUUID();
        bank = newAccount(bankCode, "ASSET");
        merchant = newAccount(merchantCode, "LIABILITY");
    }

    @Test
    void postingAnEntryQueuesOneEntryPostedMessage() {
        String ref = "capture:pay_" + UUID.randomUUID();
        long entryId = ledger.post(JournalEntry.of("Payment captured", ref,
                List.of(debit(bank, 100_000, "INR"), credit(merchant, 100_000, "INR"))));

        var rows = outboxRowsFor(entryId);
        assertThat(rows).hasSize(1);
        OutboxRow row = rows.getFirst();
        assertThat(row.topic()).isEqualTo(Topics.LEDGER_ENTRIES);
        assertThat(row.key()).isEqualTo(ref.substring("capture:".length()));
        assertThat(row.sent()).isFalse();

        EntryPosted event = json.readValue(row.payload(), EntryPosted.class);
        assertThat(event.eventId()).isEqualTo(row.eventId());
        assertThat(event.entryId()).isEqualTo(entryId);
        assertThat(event.reference()).isEqualTo(ref);
        assertThat(event.postings()).containsExactly(
                new EntryPosted.Line(bankCode, "DEBIT", 100_000, "INR"),
                new EntryPosted.Line(merchantCode, "CREDIT", 100_000, "INR"));
    }

    @Test
    void entryRolledBackMeansNoMessage() {
        String ref = "capture:pay_" + UUID.randomUUID();
        // fails AFTER the outbox insert (balance update is the last step of post)
        doThrow(new IllegalStateException("crash before commit")).when(repository).addToBalance(anyLong(), anyLong(), anyLong());
        try {
            assertThatThrownBy(() -> ledger.post(JournalEntry.of("Payment captured", ref,
                    List.of(debit(bank, 100, "INR"), credit(merchant, 100, "INR"))))).hasMessageContaining("crash");
        } finally {
            doCallRealMethod().when(repository).addToBalance(anyLong(), anyLong(), anyLong());
        }

        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE payload LIKE :p").param("p", "%" + ref + "%")
                .query(Long.class).single()).isZero();
    }

    @Test
    void reversalIsAnnouncedToo() {
        long original = ledger.post(JournalEntry.of("x", null, List.of(debit(bank, 500, "INR"), credit(merchant, 500, "INR"))));
        long reversal = ledger.reverse(original, "mistake");

        EntryPosted event = json.readValue(outboxRowsFor(reversal).getFirst().payload(), EntryPosted.class);
        assertThat(event.reversesEntryId()).isEqualTo(original);
        assertThat(event.postings()).containsExactly(
                new EntryPosted.Line(bankCode, "CREDIT", 500, "INR"),
                new EntryPosted.Line(merchantCode, "DEBIT", 500, "INR"));
    }

    @Test
    void messageKeyIsTheSubjectOfTheReference() {
        assertThat(LedgerService.messageKey(7, "capture:pay_42")).isEqualTo("pay_42");
        assertThat(LedgerService.messageKey(7, "refund:pay_42")).isEqualTo("pay_42");
        assertThat(LedgerService.messageKey(7, "pay_abc")).isEqualTo("pay_abc");     // no kind prefix
        assertThat(LedgerService.messageKey(7, null)).isEqualTo("entry-7");
        assertThat(LedgerService.messageKey(7, " ")).isEqualTo("entry-7");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    record OutboxRow(UUID eventId, String topic, String key, String payload, boolean sent) {
    }

    private List<OutboxRow> outboxRowsFor(long entryId) {
        return jdbc.sql("""
                        SELECT event_id, topic, message_key, payload, sent_at IS NOT NULL FROM outbox
                        WHERE payload::jsonb ->> 'entryId' = :id""")
                .param("id", Long.toString(entryId))
                .query((rs, n) -> new OutboxRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getBoolean(5)))
                .list();
    }

    private long newAccount(String code, String type) {
        return jdbc.sql("INSERT INTO accounts (code, name, type, currency) VALUES (:c, 'test', :t, 'INR') RETURNING id")
                .param("c", code).param("t", type).query(Long.class).single();
    }
}
