package com.recon.ledger.events.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.common.events.PaymentCaptured;
import com.recon.common.events.PaymentEvent;
import com.recon.common.events.RefundProcessed;
import com.recon.common.events.Topics;
import com.recon.ledger.LedgerServiceApplication;
import com.recon.ledger.domain.Fees;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * M4 "Done when": kill the consumer mid-stream, restart it, and balances are still exact.
 *
 * <p>The ledger runs as a SEPARATE JAVA PROCESS so the kill is a real SIGKILL ({@code kill -9}):
 * no shutdown hooks, no last offset commit, a DB transaction possibly half-way. Then a fresh process
 * takes over from whatever offsets were last committed.
 */
@Testcontainers
class KillTheConsumerTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.1");

    static final int MERCHANTS = 10;
    static final int CAPTURES = 600;
    static final int REFUNDS = 300;
    static final int DUPLICATES = 100;          // the same message sent again later: 1,000 messages in total
    static final int FEE_BPS = 175;             // 1.75%: plenty of HALF_UP rounding in the mix
    static final int GST_BPS = 1800;

    private final JsonMapper json = JsonMapper.builder().build();

    /** Every ledger process started, so none outlives the test even if it fails half-way. */
    private final List<Process> started = new ArrayList<>();

    @AfterEach
    void killLeftovers() throws InterruptedException {
        for (Process p : started) {
            p.destroyForcibly().waitFor();
        }
    }

    @Test
    void killedTwiceMidStreamAndEveryBalanceIsStillExact() throws Exception {
        createTopics();

        // 1. First consumer process: starting it also runs the Flyway migrations.
        Process first = startLedger("first");
        awaitSchema();
        List<String> merchants = createMerchants();
        Stream stream = generate(merchants, new Random(42));

        // 2. Publish the whole stream; the consumer is already eating it.
        produce(stream.messages());

        // 3. kill -9 at ~30%, again at ~65% (of the 900 distinct events), then let a third process finish.
        int unique = stream.uniqueEvents();
        long atFirstKill = killWhenProcessed(first, unique * 30 / 100);
        Process second = startLedger("second");
        long atSecondKill = killWhenProcessed(second, unique * 65 / 100);
        startLedger("third");

        awaitProcessed(unique, Duration.ofMinutes(2));
        Thread.sleep(2_000);   // anything still in flight would show up as an extra entry now

        System.out.printf("killed at %d and %d processed events; redelivered-and-skipped after restarts: %d%n",
                atFirstKill, atSecondKill, countInLogs("already processed, skipped"));

        // Every distinct event became exactly one entry. No duplicates, nothing lost.
        assertThat(count("SELECT count(*) FROM processed_events")).isEqualTo(unique);
        assertThat(count("SELECT count(*) FROM processed_events WHERE entry_id IS NULL")).isZero();
        assertThat(count("SELECT count(*) FROM journal_entries")).isEqualTo(unique);

        // Every merchant's balance is exactly what the model says.
        for (String m : merchants) {
            assertThat(liabilityBalance("merchant_payable:" + m + ":INR")).as(m).isEqualTo(stream.owedTo().get(m));
        }
        assertThat(assetBalance("bank_settlement_clearing")).isEqualTo(stream.bank());
        assertThat(liabilityBalance("pg_fees")).isEqualTo(stream.fees());
        assertThat(liabilityBalance("gst_payable")).isEqualTo(stream.gst());

        // The balance snapshots (M2) agree with the postings for every account.
        assertThat(count("""
                SELECT count(*) FROM accounts a
                LEFT JOIN account_balances b ON b.account_id = a.id
                LEFT JOIN (SELECT account_id,
                                  SUM(amount) FILTER (WHERE direction = 'DEBIT')  AS d,
                                  SUM(amount) FILTER (WHERE direction = 'CREDIT') AS c
                           FROM postings GROUP BY account_id) p ON p.account_id = a.id
                WHERE COALESCE(b.total_debits, 0) <> COALESCE(p.d, 0)
                   OR COALESCE(b.total_credits, 0) <> COALESCE(p.c, 0)""")).isZero();
    }

    // ── the stream and its expected outcome ─────────────────────────────────

    record Stream(List<PaymentEvent> messages, int uniqueEvents, Map<String, Long> owedTo,
                  long bank, long fees, long gst) {
    }

    /** Captures, partial refunds (never more than captured) and re-sent duplicates, plus the expected balances. */
    private static Stream generate(List<String> merchants, Random random) {
        List<PaymentEvent> messages = new ArrayList<>();
        List<PaymentCaptured> captures = new ArrayList<>();
        Map<String, Long> refundable = new HashMap<>();
        Map<String, Long> owedTo = new HashMap<>();
        merchants.forEach(m -> owedTo.put(m, 0L));
        long bank = 0, fees = 0, gst = 0;

        int refunds = 0;
        while (captures.size() < CAPTURES || refunds < REFUNDS) {
            boolean doRefund = !captures.isEmpty() && refunds < REFUNDS
                    && (captures.size() == CAPTURES || random.nextInt(3) == 0);
            if (!doRefund) {
                String m = merchants.get(random.nextInt(merchants.size()));
                long amount = 100 + random.nextInt(5_000_000);           // ₹1 .. ₹50,000
                var c = new PaymentCaptured(UUID.randomUUID(), 1, Instant.now(), "pay_" + UUID.randomUUID(), m, amount, "INR");
                messages.add(c);
                captures.add(c);
                refundable.put(c.paymentId(), amount);
                long fee = Fees.percentOf(amount, FEE_BPS);
                long tax = Fees.percentOf(fee, GST_BPS);
                owedTo.merge(m, amount - fee - tax, Long::sum);
                bank += amount;
                fees += fee;
                gst += tax;
            } else {
                var c = captures.get(random.nextInt(captures.size()));
                long left = refundable.get(c.paymentId());
                if (left == 0) {
                    continue;
                }
                long amount = 1 + (long) (random.nextDouble() * left);
                var r = new RefundProcessed(UUID.randomUUID(), 1, Instant.now(), c.paymentId(), c.merchantId(), amount, "INR");
                messages.add(r);
                refundable.put(c.paymentId(), left - amount);
                owedTo.merge(c.merchantId(), -amount, Long::sum);
                bank -= amount;
                refunds++;
            }
        }
        int unique = messages.size();
        for (int i = 0; i < DUPLICATES; i++) {
            // re-send an earlier message; it lands after the original on the same partition (same key)
            int at = unique / 2 + random.nextInt(unique / 2);
            messages.add(at, messages.get(random.nextInt(at)));
        }
        return new Stream(messages, unique, owedTo, bank, fees, gst);
    }

    // ── the ledger as a separate process ────────────────────────────────────

    private Process startLedger(String name) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var command = List.of(java, "-Xmx384m", "-cp", System.getProperty("java.class.path"),
                LedgerServiceApplication.class.getName(),
                "--spring.main.web-application-type=none",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers(),
                // after a kill -9 the broker only notices the dead consumer when its session times out
                "--spring.kafka.consumer.properties.session.timeout.ms=6000",
                "--spring.kafka.consumer.properties.heartbeat.interval.ms=1000",
                "--ledger.kafka.enabled=true");
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(logFile(name))
                .start();
        started.add(process);
        return process;
    }

    private long killWhenProcessed(Process ledger, int target) throws Exception {
        awaitProcessed(target, Duration.ofMinutes(2));
        ledger.destroyForcibly();                 // SIGKILL: the JVM gets no chance to clean up
        ledger.waitFor();
        return count("SELECT count(*) FROM processed_events");
    }

    private static File logFile(String name) {
        return new File("target/kill-test-" + name + ".log");
    }

    private static long countInLogs(String text) throws IOException {
        long n = 0;
        for (String name : List.of("first", "second", "third")) {
            Path p = logFile(name).toPath();
            if (Files.exists(p)) {
                n += Files.readAllLines(p).stream().filter(l -> l.contains(text)).count();
            }
        }
        return n;
    }

    // ── Kafka ───────────────────────────────────────────────────────────────

    /** Created up front with 3 partitions, so the broker doesn't auto-create a 1-partition topic on first send. */
    private static void createTopics() throws Exception {
        try (var admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(
                    new NewTopic(Topics.PAYMENTS, KafkaConfig.PARTITIONS, (short) 1),
                    new NewTopic(Topics.PAYMENTS_DLT, KafkaConfig.PARTITIONS, (short) 1))).all().get();
        }
    }

    private void produce(List<PaymentEvent> messages) {
        Map<String, Object> props = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.ACKS_CONFIG, "all");
        try (var producer = new KafkaProducer<String, String>(props)) {
            for (PaymentEvent e : messages) {
                producer.send(new ProducerRecord<>(Topics.PAYMENTS, e.paymentId(), json.writeValueAsString(e)));
            }
            producer.flush();
        }
    }

    // ── database ────────────────────────────────────────────────────────────

    private static Connection db() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static long count(String sql) throws SQLException {
        try (var c = db(); var s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static void awaitSchema() throws Exception {
        long deadline = System.nanoTime() + Duration.ofMinutes(1).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                count("SELECT count(*) FROM merchant_pricing");
                return;
            } catch (SQLException notYet) {
                Thread.sleep(200);
            }
        }
        throw new AssertionError("ledger never created its schema; see " + logFile("first").getAbsolutePath());
    }

    private static void awaitProcessed(long target, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (count("SELECT count(*) FROM processed_events") < target) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("only " + count("SELECT count(*) FROM processed_events") + " of " + target
                        + " events processed; see target/kill-test-*.log");
            }
            Thread.sleep(20);
        }
    }

    private static List<String> createMerchants() throws SQLException {
        List<String> ids = new ArrayList<>();
        try (var c = db(); var s = c.prepareStatement(
                "INSERT INTO merchant_pricing (merchant_id, fee_bps, gst_bps) VALUES (?, ?, ?)")) {
            for (int i = 0; i < MERCHANTS; i++) {
                String id = "m_kill_" + i;
                s.setString(1, id);
                s.setInt(2, FEE_BPS);
                s.setInt(3, GST_BPS);
                s.executeUpdate();
                ids.add(id);
            }
        }
        return ids;
    }

    /** debits − credits, for an asset. */
    private static long assetBalance(String code) throws SQLException {
        return -liabilityBalance(code);
    }

    /** credits − debits, for a liability or revenue account. */
    private static long liabilityBalance(String code) throws SQLException {
        try (var c = db(); var s = c.prepareStatement("""
                SELECT COALESCE(SUM(CASE p.direction WHEN 'CREDIT' THEN p.amount ELSE -p.amount END), 0)
                FROM postings p JOIN accounts a ON a.id = p.account_id WHERE a.code = ?""")) {
            s.setString(1, code);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
