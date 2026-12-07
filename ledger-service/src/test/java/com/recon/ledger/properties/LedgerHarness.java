package com.recon.ledger.properties;

import com.recon.ledger.LedgerServiceApplication;
import com.recon.ledger.idempotency.IdempotencyService;
import com.recon.ledger.persistence.LedgerRepository;
import com.recon.ledger.service.LedgerService;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The real ledger (Spring context + Postgres in a container) for jqwik properties.
 *
 * <p>jqwik doesn't use Spring's test runner, so we start both by hand ONCE and share them across every try.
 * Starting a fresh database per try would make 1000 tries take an hour. Tries stay independent anyway,
 * because each scenario creates its own brand-new accounts (the journal is append-only, so nothing can be
 * cleaned up, and nothing needs to be).
 */
public final class LedgerHarness {

    private static LedgerHarness instance;

    public final LedgerService ledger;
    public final IdempotencyService idempotency;
    public final LedgerRepository repository;
    public final JdbcClient jdbc;

    private final PostgreSQLContainer postgres;
    private final ConfigurableApplicationContext context;

    private LedgerHarness() {
        postgres = new PostgreSQLContainer("postgres:17-alpine");
        postgres.start();
        context = new SpringApplicationBuilder(LedgerServiceApplication.class)
                // Command-line args, NOT .properties(): those are defaults with the lowest priority,
                // so application-local.yml would override them and we'd connect to localhost:5432.
                .run(
                        "--spring.main.web-application-type=none",
                        "--spring.main.banner-mode=off",
                        "--logging.level.root=WARN",
                        "--spring.datasource.url=" + postgres.getJdbcUrl(),
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword());
        ledger = context.getBean(LedgerService.class);
        idempotency = context.getBean(IdempotencyService.class);
        repository = context.getBean(LedgerRepository.class);
        jdbc = context.getBean(JdbcClient.class);
    }

    public static synchronized LedgerHarness get() {
        if (instance == null) {
            instance = new LedgerHarness();
        }
        return instance;
    }

    public static synchronized void shutdown() {
        if (instance != null) {
            instance.context.close();
            instance.postgres.stop();
            instance = null;
        }
    }

    public long newAccount(String type, String currency) {
        return jdbc.sql("INSERT INTO accounts (code, name, type, currency) VALUES (:code, 'prop', :type, :cur) RETURNING id")
                .param("code", "prop_" + UUID.randomUUID())
                .param("type", type)
                .param("cur", currency)
                .query(Long.class)
                .single();
    }

    // ── read helpers for the properties ──────────────────────────────────────

    /** {debits, credits} from the snapshot table (what GET /balance returns). */
    public long[] snapshot(long accountId) {
        return repository.snapshotTotals(accountId);
    }

    /** {debits, credits} recomputed from scratch by replaying (summing) every posting of the account. */
    public long[] replay(long accountId) {
        return repository.sumDebitsAndCredits(accountId);
    }

    /**
     * A fingerprint (MD5) of everything stored for these entries: entry rows and their posting rows.
     * If any column of any of them ever changed, the fingerprint changes.
     */
    public String fingerprint(List<Long> entryIds) {
        if (entryIds.isEmpty()) {
            return "none";
        }
        return jdbc.sql("""
                        SELECT md5(
                          (SELECT string_agg(concat_ws('|', id, description, reference, reverses_entry_id, created_at), ',' ORDER BY id)
                             FROM journal_entries WHERE id IN (:ids))
                          || '#' ||
                          (SELECT string_agg(concat_ws('|', id, entry_id, account_id, direction, amount, currency, created_at), ',' ORDER BY id)
                             FROM postings WHERE entry_id IN (:ids)))""")
                .param("ids", entryIds)
                .query(String.class)
                .single();
    }
}
