package com.recon.recon.classify;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.banksim.InjectedIssue;
import com.recon.recon.matching.ReconRunService;
import com.recon.recon.settlement.SettlementImporter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The exam: a balanced sample of real breaks (same number per true cause), each classified by the rules and by
 * the model, scored against bank-sim's answer key. Slow (seconds per break on CPU), so it only runs when asked:
 * {@code ./mvnw -pl recon-service test -Dtest=ClassifierEval -Dollama=true [-DperCategory=40]}
 * Writes target/eval/results.csv, target/eval/report.txt and target/eval/hand-labels.txt.
 */
@SpringBootTest
@Testcontainers
@EnabledIfSystemProperty(named = "ollama", matches = "true")
class ClassifierEval {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final LocalDate DAY = LocalDate.of(2031, 9, 14);
    static final long SEED = 2031;

    @Autowired SettlementImporter importer;
    @Autowired ReconRunService runs;
    @Autowired EvidenceBuilder evidence;
    @Autowired RulesClassifier rules;
    @Autowired AiClassifier ai;
    @Autowired JdbcClient jdbc;

    record Row(long breakId, BreakCategory truth, Suggestion rules, Suggestion ai, double seconds, String facts) {
    }

    @Test
    void exam(@TempDir Path dir) throws Exception {
        int perCategory = Integer.getInteger("perCategory", 40);
        Map<Long, InjectedIssue.Category> truth = BrokenDay.load(DAY, 4_000, SEED, jdbc, importer, runs, dir);

        // same number of breaks per true cause, picked at random but repeatably
        Map<BreakCategory, List<Long>> byCause = new EnumMap<>(BreakCategory.class);
        new TreeMap<>(truth).forEach((id, c) ->
                byCause.computeIfAbsent(BreakCategory.valueOf(c.name()), k -> new ArrayList<>()).add(id));
        Random random = new Random(SEED);
        List<Long> sample = new ArrayList<>();
        for (BreakCategory c : BreakCategory.values()) {
            List<Long> ids = byCause.getOrDefault(c, List.of());
            assertThat(ids).as("breaks caused by " + c).hasSizeGreaterThanOrEqualTo(perCategory);
            List<Long> shuffled = new ArrayList<>(ids);
            Collections.shuffle(shuffled, random);
            sample.addAll(shuffled.subList(0, perCategory));
        }
        Collections.shuffle(sample, random);

        Path out = Path.of("target", "eval");
        Files.createDirectories(out);
        List<Row> rows = new ArrayList<>();
        StringBuilder csv = new StringBuilder("break_id,truth,rules,ai,ai_confidence,ai_seconds,ai_explanation\n");
        for (long id : sample) {
            Evidence e = evidence.forBreak(id);
            Suggestion byRules = rules.classify(e);
            long start = System.nanoTime();
            Suggestion byAi = ai.classify(e);
            Row r = new Row(id, BreakCategory.valueOf(truth.get(id).name()), byRules, byAi,
                    (System.nanoTime() - start) / 1e9, e.describe());
            rows.add(r);
            csv.append("%d,%s,%s,%s,%.2f,%.1f,\"%s\"%n".formatted(id, r.truth(), byRules.category(), byAi.category(),
                    byAi.confidence(), r.seconds(), byAi.explanation().replace("\"", "'")));
            Files.writeString(out.resolve("results.csv"), csv);      // after every break: progress survives a crash
            System.out.printf("[%d/%d] break %d truth %-14s rules %-14s ai %-14s %4.1fs%n", rows.size(), sample.size(),
                    id, r.truth(), byRules.category(), byAi.category(), r.seconds());
        }

        String report = score("RULES", rows, true) + "\n" + score("AI (" + ai.name() + ")", rows, false)
                + "\nAI time per break: %.1fs average%n".formatted(rows.stream().mapToDouble(Row::seconds).average().orElse(0));
        Files.writeString(out.resolve("report.txt"), report);
        Files.writeString(out.resolve("hand-labels.txt"), handLabelSheet(rows, random));
        System.out.println(report);
        assertThat(rows).hasSize(perCategory * BreakCategory.values().length);
    }

    /** accuracy, per-cause recall and the confusion matrix (rows = truth, columns = what the classifier said) */
    static String score(String title, List<Row> rows, boolean useRules) {
        BreakCategory[] cats = BreakCategory.values();
        int[][] m = new int[cats.length][cats.length];
        int right = 0;
        for (Row r : rows) {
            BreakCategory said = (useRules ? r.rules() : r.ai()).category();
            m[r.truth().ordinal()][said.ordinal()]++;
            right += said == r.truth() ? 1 : 0;
        }
        StringBuilder s = new StringBuilder("%s: %d of %d right = %.1f%%%n".formatted(title, right, rows.size(),
                100.0 * right / rows.size()));
        s.append("%-15s".formatted("truth \\ said"));
        for (BreakCategory c : cats) {
            s.append("%9s".formatted(c.name().substring(0, Math.min(8, c.name().length()))));
        }
        s.append("   recall\n");
        for (BreakCategory t : cats) {
            int total = 0;
            s.append("%-15s".formatted(t));
            for (BreakCategory c : cats) {
                s.append("%9d".formatted(m[t.ordinal()][c.ordinal()]));
                total += m[t.ordinal()][c.ordinal()];
            }
            s.append("   %5.1f%%%n".formatted(total == 0 ? 0 : 100.0 * m[t.ordinal()][t.ordinal()] / total));
        }
        return s.toString();
    }

    /** 10 per cause from the sample, shuffled, facts only: what a person sees without the answer */
    static String handLabelSheet(List<Row> rows, Random random) {
        List<Row> pick = new ArrayList<>();
        for (BreakCategory c : BreakCategory.values()) {
            rows.stream().filter(r -> r.truth() == c).limit(10).forEach(pick::add);
        }
        Collections.shuffle(pick, random);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < pick.size(); i++) {
            s.append("#%d (break %d)%n%s%n%n".formatted(i + 1, pick.get(i).breakId(), pick.get(i).facts()));
        }
        return s.toString();
    }
}
