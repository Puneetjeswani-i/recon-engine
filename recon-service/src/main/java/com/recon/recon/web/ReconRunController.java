package com.recon.recon.web;

import com.recon.recon.matching.ReconRunService;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 *   POST /recon-runs                    {"from":"2026-12-08","to":"2026-12-08"} → runs it, returns the summary
 *   GET  /recon-runs/{id}/summary       counts and amounts per outcome
 *   GET  /recon-runs/{id}/results?outcome=UNMATCHED_INTERNAL&limit=100
 * </pre>
 */
@RestController
@RequestMapping("/recon-runs")
public class ReconRunController {

    static final Set<String> OUTCOMES = Set.of("MATCHED", "UNMATCHED_INTERNAL", "UNMATCHED_BANK", "DUPLICATE");

    private final ReconRunService runs;
    private final JdbcClient jdbc;

    public ReconRunController(ReconRunService runs, JdbcClient jdbc) {
        this.runs = runs;
        this.jdbc = jdbc;
    }

    public record RunRequest(LocalDate from, LocalDate to) {
    }

    public record OutcomeTotal(long count, long amount) {
    }

    /** @param matchedByRule MATCHED split by the rule that matched it, with that rule's share of our txns */
    public record Summary(long id, LocalDate from, LocalDate to, String status, int internalCount, int bankCount,
                          Map<String, OutcomeTotal> outcomes, double matchRatePercent,
                          Map<String, RuleTotal> matchedByRule) {
    }

    public record RuleTotal(long count, long amount, double percentOfInternal) {
    }

    public record Result(String outcome, String rule, Double confidence, Long entryId, Long settlementLineId,
                         String paymentId, String type, long amount) {
    }

    @PostMapping
    ResponseEntity<Summary> run(@RequestBody RunRequest request) {
        if (request == null || request.from() == null || request.to() == null) {
            throw new IllegalArgumentException("from and to are required");
        }
        long id = runs.run(request.from(), request.to());
        return ResponseEntity.status(HttpStatus.CREATED).body(summary(id));
    }

    @GetMapping("/{id}/summary")
    Summary summary(@PathVariable long id) {
        var run = jdbc.sql("""
                        SELECT period_from, period_to, status, COALESCE(internal_count, 0), COALESCE(bank_count, 0)
                        FROM recon_runs WHERE id = :id""")
                .param("id", id)
                .query((rs, n) -> new Object[] {rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class),
                        rs.getString(3), rs.getInt(4), rs.getInt(5)})
                .optional()
                .orElseThrow(() -> new ReconRunNotFoundException(id));

        Map<String, OutcomeTotal> outcomes = new TreeMap<>();
        OUTCOMES.forEach(o -> outcomes.put(o, new OutcomeTotal(0, 0)));
        jdbc.sql("SELECT outcome, count(*), COALESCE(sum(amount), 0) FROM match_results WHERE run_id = :id GROUP BY outcome")
                .param("id", id)
                .query((rs, n) -> outcomes.put(rs.getString(1), new OutcomeTotal(rs.getLong(2), rs.getLong(3))))
                .list();

        int internalCount = (int) run[3];
        long matched = outcomes.get("MATCHED").count();
        Map<String, RuleTotal> byRule = new TreeMap<>();
        jdbc.sql("""
                        SELECT rule, count(*), COALESCE(sum(amount), 0) FROM match_results
                        WHERE run_id = :id AND outcome = 'MATCHED' GROUP BY rule""")
                .param("id", id)
                .query((rs, n) -> byRule.put(rs.getString(1),
                        new RuleTotal(rs.getLong(2), rs.getLong(3), percent(rs.getLong(2), internalCount))))
                .list();
        return new Summary(id, (LocalDate) run[0], (LocalDate) run[1], (String) run[2], internalCount, (int) run[4],
                outcomes, internalCount == 0 ? 100.0 : percent(matched, internalCount), byRule);
    }

    /** Two decimals, e.g. 99.27. */
    private static double percent(long part, long whole) {
        return whole == 0 ? 0.0 : Math.round(part * 10_000.0 / whole) / 100.0;
    }

    @GetMapping("/{id}/results")
    List<Result> results(@PathVariable long id, @RequestParam String outcome,
                         @RequestParam(defaultValue = "100") int limit) {
        if (!OUTCOMES.contains(outcome)) {
            throw new IllegalArgumentException("outcome must be one of " + OUTCOMES);
        }
        summary(id);   // 404 if the run doesn't exist
        return jdbc.sql("""
                        SELECT outcome, rule, confidence, entry_id, settlement_line_id, payment_id, type, amount
                        FROM match_results WHERE run_id = :id AND outcome = :o ORDER BY id LIMIT :limit""")
                .param("id", id).param("o", outcome).param("limit", Math.clamp(limit, 1, 1_000))
                .query((rs, n) -> new Result(rs.getString(1), rs.getString(2),
                        rs.getBigDecimal(3) == null ? null : rs.getBigDecimal(3).doubleValue(),
                        (Long) rs.getObject(4), (Long) rs.getObject(5), rs.getString(6), rs.getString(7), rs.getLong(8)))
                .list();
    }
}
