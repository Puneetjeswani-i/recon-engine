package com.recon.ledger.outbox;

import static com.recon.ledger.domain.Posting.credit;
import static com.recon.ledger.domain.Posting.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.recon.common.events.EntryPosted;
import com.recon.common.events.Topics;
import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.service.LedgerService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {"ledger.kafka.enabled=true", "ledger.outbox.poll-interval=100ms"})
@Testcontainers
class OutboxPublisherTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.1");

    @Autowired
    LedgerService ledger;

    @Autowired
    OutboxPublisher publisher;

    @Autowired
    JdbcClient jdbc;

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void postedEntryIsPublishedAndMarkedSent() {
        long bank = newAccount("ASSET");
        long merchant = newAccount("LIABILITY");
        String payment = "pay_" + UUID.randomUUID();

        long entryId = ledger.post(JournalEntry.of("Payment captured", "capture:" + payment,
                List.of(debit(bank, 100_000, "INR"), credit(merchant, 100_000, "INR"))));

        var records = readTopic(r -> payment.equals(r.key()), 1);
        EntryPosted event = json.readValue(records.getFirst().value(), EntryPosted.class);
        assertThat(event.entryId()).isEqualTo(entryId);
        assertThat(event.reference()).isEqualTo("capture:" + payment);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbc.sql("SELECT sent_at IS NOT NULL FROM outbox WHERE event_id = :id")
                        .param("id", event.eventId()).query(Boolean.class).single()).isTrue());
    }

    /**
     * 500 queued messages, the scheduled poller PLUS 4 threads calling publishBatch() at the same time.
     * With FOR UPDATE SKIP LOCKED every message is sent exactly once (in this crash-free run).
     */
    @Test
    void racingPollersSendEachMessageOnce() throws Exception {
        String run = "race-" + UUID.randomUUID();
        int messages = 500;
        for (int i = 0; i < messages; i++) {
            jdbc.sql("INSERT INTO outbox (event_id, topic, message_key, payload) VALUES (:id, :t, :k, :p)")
                    .param("id", UUID.randomUUID()).param("t", Topics.LEDGER_ENTRIES)
                    .param("k", run).param("p", run + "#" + i).update();
        }

        var start = new CountDownLatch(1);
        List<Future<Integer>> sent = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int t = 0; t < 4; t++) {
                Callable<Integer> poller = () -> {
                    start.await();
                    int total = 0;
                    for (int round = 0; round < 20; round++) {
                        total += publisher.publishBatch();
                    }
                    return total;
                };
                sent.add(pool.submit(poller));
            }
            start.countDown();
        }

        var records = readTopic(r -> run.equals(r.key()), messages);
        Map<String, Integer> timesSeen = new HashMap<>();
        records.forEach(r -> timesSeen.merge(r.value(), 1, Integer::sum));
        assertThat(timesSeen).hasSize(messages);
        assertThat(timesSeen.values()).allMatch(n -> n == 1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE message_key = :k AND sent_at IS NULL")
                .param("k", run).query(Long.class).single()).isZero();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** Reads ledger.entries from the start until {@code expected} matching records arrived, then 2 s more for extras. */
    private List<ConsumerRecord<String, String>> readTopic(java.util.function.Predicate<ConsumerRecord<String, String>> match,
                                                           int expected) {
        Map<String, Object> props = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "reader-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (var consumer = new KafkaConsumer<String, String>(props)) {
            consumer.subscribe(List.of(Topics.LEDGER_ENTRIES));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            long extraUntil = Long.MAX_VALUE;
            while (System.nanoTime() < Math.min(deadline, extraUntil)) {
                for (var r : consumer.poll(Duration.ofMillis(300))) {
                    if (match.test(r)) {
                        found.add(r);
                    }
                }
                if (found.size() >= expected && extraUntil == Long.MAX_VALUE) {
                    extraUntil = System.nanoTime() + Duration.ofSeconds(2).toNanos();
                }
            }
        }
        assertThat(found).as("records read").hasSizeGreaterThanOrEqualTo(expected);
        return found;
    }

    private long newAccount(String type) {
        return jdbc.sql("INSERT INTO accounts (code, name, type, currency) VALUES (:c, 'test', :t, 'INR') RETURNING id")
                .param("c", "test_" + UUID.randomUUID()).param("t", type).query(Long.class).single();
    }
}
