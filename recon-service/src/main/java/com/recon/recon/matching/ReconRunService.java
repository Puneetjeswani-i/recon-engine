package com.recon.recon.matching;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs reconciliation for a period of TRANSACTION dates:
 * <ol>
 *   <li>internal side: ledger_txns, minus entries that were reversed;</li>
 *   <li>bank side: settlement lines from COMPLETED files (any file: a delayed row in a later file still belongs
 *       to its transaction date);</li>
 *   <li>both sides are loaded {@link #WINDOW_DAYS} wider than the period, because the bank may date a
 *       transaction a day off. Those extra items are only OFFERED as partners;</li>
 *   <li>each rule takes what the previous ones left; what nobody placed is UNMATCHED_INTERNAL / UNMATCHED_BANK;</li>
 *   <li>a result is stored only by the run that OWNS it, so no result is reported by two runs:
 *       MATCHED and UNMATCHED_INTERNAL by the run whose period holds our txn's date, UNMATCHED_BANK and
 *       DUPLICATE by the run whose period holds the bank line's date;</li>
 *   <li>the run is never changed afterwards.</li>
 * </ol>
 */
@Service
public class ReconRunService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ReconRunService.class);


    /** How far the bank's transaction date may be from ours. */
    public static final int WINDOW_DAYS = 1;

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate batch;
    private final List<MatchRule> rules;

    private final com.recon.recon.breaks.BreakService breaks;
    private final ReconMetrics metrics;

    public ReconRunService(JdbcClient jdbc, NamedParameterJdbcTemplate batch, com.recon.recon.breaks.BreakService breaks,
                           ReconMetrics metrics) {
        this.jdbc = jdbc;
        this.metrics = metrics;
        this.batch = batch;
        this.breaks = breaks;
        this.rules = List.of(new ExactMatchRule(), new AmountDateRule(), new PayoutRule());   // strictest first
    }

    @Transactional
    public long run(LocalDate from, LocalDate to) {
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from " + from + " is after to " + to);
        }
        var stopwatch = metrics.start();
        var phases = new PhaseTimer();          // M12: where does a run spend its time?
        long runId = jdbc.sql("INSERT INTO recon_runs (period_from, period_to, status) VALUES (:f, :t, 'RUNNING') RETURNING id")
                .param("f", from).param("t", to).query(Long.class).single();

        List<InternalTxn> internal = loadInternal(from.minusDays(WINDOW_DAYS), to.plusDays(WINDOW_DAYS));
        phases.lap("load_internal");
        List<BankLine> bank = loadBank(from.minusDays(WINDOW_DAYS), to.plusDays(WINDOW_DAYS));
        phases.lap("load_bank");
        Predicate<LocalDate> inPeriod = d -> !d.isBefore(from) && !d.isAfter(to);

        List<MapSqlParameterSource> rows = new ArrayList<>();
        List<InternalTxn> leftInternal = internal;
        List<BankLine> leftBank = bank;
        for (MatchRule rule : rules) {
            RuleResult r = rule.apply(leftInternal, leftBank);
            checkEverythingAccountedFor(rule, leftInternal, leftBank, r);
            r.matches().stream().filter(m -> inPeriod.test(m.internal().txnDate()))
                    .forEach(m -> rows.add(row(runId, "MATCHED", rule.name(), m.confidence(), m.internal().entryId(),
                            m.bank().lineId(), m.internal().paymentId(), m.internal().type(), m.internal().amount())));
            r.duplicates().stream().filter(b -> inPeriod.test(b.txnDate()))
                    .forEach(b -> rows.add(row(runId, "DUPLICATE", rule.name(), null, null, b.lineId(), b.paymentId(), b.type(), b.gross())));
            leftInternal = r.leftoverInternal();
            leftBank = r.leftoverBank();
            phases.lap("rule_" + rule.name());
        }
        leftInternal.stream().filter(t -> inPeriod.test(t.txnDate()))
                .forEach(t -> rows.add(row(runId, "UNMATCHED_INTERNAL", null, null, t.entryId(), null, t.paymentId(), t.type(), t.amount())));
        leftBank.stream().filter(b -> inPeriod.test(b.txnDate()))
                .forEach(b -> rows.add(row(runId, "UNMATCHED_BANK", null, null, null, b.lineId(), b.paymentId(), b.type(), b.gross())));

        phases.lap("collect_results");
        batch.batchUpdate("""
                INSERT INTO match_results (run_id, outcome, rule, confidence, entry_id, settlement_line_id, payment_id, type, amount)
                VALUES (:run, :outcome, :rule, :confidence, :entry, :line, :payment, :type, :amount)""",
                rows.toArray(MapSqlParameterSource[]::new));
        phases.lap("save_results");
        breaks.syncFromRun(runId, from, to);
        phases.lap("sync_breaks");     // open / keep / auto-resolve the work items, same transaction
        jdbc.sql("""
                        UPDATE recon_runs SET status = 'COMPLETED', internal_count = :i, bank_count = :b, finished_at = now()
                        WHERE id = :id""")
                .param("i", internal.stream().filter(t -> inPeriod.test(t.txnDate())).count())
                .param("b", bank.stream().filter(b -> inPeriod.test(b.txnDate())).count())
                .param("id", runId).update();
        long internalInPeriod = internal.stream().filter(t -> inPeriod.test(t.txnDate())).count();
        java.util.Map<String, Long> byOutcome = rows.stream().collect(java.util.stream.Collectors.groupingBy(
                r -> (String) r.getValue("outcome"), java.util.stream.Collectors.counting()));
        metrics.runFinished(internalInPeriod, byOutcome.getOrDefault("MATCHED", 0L), byOutcome);
        phases.lap("finish");
        metrics.phases(phases.laps());
        metrics.stop(stopwatch);
        // key-values become their own JSON fields in structured logs: searchable as runId=8, not by reading text
        log.atInfo().setMessage("recon run finished").addKeyValue("runId", runId).addKeyValue("from", from)
                .addKeyValue("to", to).addKeyValue("internal", internalInPeriod)
                .addKeyValue("matched", byOutcome.getOrDefault("MATCHED", 0L))
                .addKeyValue("phasesMs", phases.summaryMs()).log();
        return runId;
    }

    /**
     * A rule that loses or invents items would make the run silently wrong, so check it every time: every input
     * comes out exactly once. The one exception: a one-to-many rule's bank line appears in each of its matches.
     */
    private static void checkEverythingAccountedFor(MatchRule rule, List<InternalTxn> internal, List<BankLine> bank, RuleResult r) {
        List<Long> internalOut = new ArrayList<>();
        r.matches().forEach(m -> internalOut.add(m.internal().entryId()));
        r.leftoverInternal().forEach(t -> internalOut.add(t.entryId()));

        List<Long> matchedLines = r.matches().stream().map(m -> m.bank().lineId()).toList();
        List<Long> bankOut = new ArrayList<>(rule.oneToMany() ? matchedLines.stream().distinct().toList() : matchedLines);
        r.duplicates().forEach(b -> bankOut.add(b.lineId()));
        r.leftoverBank().forEach(b -> bankOut.add(b.lineId()));

        boolean internalOk = sameExactlyOnce(internalOut, internal.stream().map(InternalTxn::entryId).toList());
        boolean bankOk = sameExactlyOnce(bankOut, bank.stream().map(BankLine::lineId).toList());
        if (!internalOk || !bankOk) {
            throw new IllegalStateException("rule " + rule.name() + " lost or invented items: internal " + internal.size()
                    + " in, " + internalOut.size() + " out; bank " + bank.size() + " in, " + bankOut.size() + " out");
        }
    }

    private static boolean sameExactlyOnce(List<Long> out, List<Long> in) {
        return out.size() == in.size() && new java.util.HashSet<>(out).size() == out.size()
                && new java.util.HashSet<>(out).equals(new java.util.HashSet<>(in));
    }

    private static MapSqlParameterSource row(long run, String outcome, String rule, Double confidence, Long entry, Long line,
                                             String payment, String type, long amount) {
        return new MapSqlParameterSource()
                .addValue("run", run).addValue("outcome", outcome).addValue("rule", rule).addValue("confidence", confidence)
                .addValue("entry", entry).addValue("line", line)
                .addValue("payment", payment).addValue("type", type).addValue("amount", amount);
    }

    private List<InternalTxn> loadInternal(LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        SELECT t.entry_id, t.payment_id,
                               CASE t.kind WHEN 'CAPTURE' THEN 'SALE' ELSE t.kind END, t.amount, t.txn_date, t.merchant_id
                        FROM ledger_txns t
                        WHERE t.txn_date BETWEEN :f AND :t
                          AND NOT EXISTS (SELECT 1 FROM ledger_reversals r WHERE r.reversed_entry_id = t.entry_id)
                        ORDER BY t.entry_id""")
                .param("f", from).param("t", to)
                .query((rs, n) -> new InternalTxn(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getObject(5, LocalDate.class), rs.getString(6)))
                .list();
    }

    private List<BankLine> loadBank(LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        SELECT l.id, l.payment_id, l.type, l.gross, l.txn_date, l.merchant_id
                        FROM settlement_lines l JOIN settlement_files f ON f.id = l.file_id
                        WHERE f.status = 'COMPLETED' AND l.txn_date BETWEEN :f AND :t
                        ORDER BY l.file_id, l.line_number""")
                .param("f", from).param("t", to)
                .query((rs, n) -> new BankLine(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getObject(5, LocalDate.class), rs.getString(6)))
                .list();
    }
}
