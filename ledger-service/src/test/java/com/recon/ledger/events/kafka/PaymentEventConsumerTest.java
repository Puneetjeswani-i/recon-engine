package com.recon.ledger.events.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.recon.common.events.PaymentCaptured;
import com.recon.common.events.PaymentEvent;
import com.recon.common.events.Topics;
import com.recon.ledger.events.PaymentEventHandler;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** Real Kafka + real Postgres: events go in through the topic, entries (or dead letters) come out. */
@SpringBootTest(properties = {
        "ledger.kafka.enabled=true",
        "ledger.kafka.retry.initial-interval=50ms",   // keep the retry tests fast
        "ledger.kafka.retry.max-interval=200ms",
        "ledger.kafka.retry.max-retries=2"            // → 3 attempts in total before the DLT
})
@Testcontainers
class PaymentEventConsumerTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.1");

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    io.micrometer.core.instrument.MeterRegistry meters;

    /** The real handler, wrapped so a test can count calls or make it fail. */
    @MockitoSpyBean
    PaymentEventHandler handler;

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void capturedEventBecomesAJournalEntry() {
        var event = captured(newMerchant(), 100_000);

        send(event);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(entriesFor(event)).isEqualTo(1));
        assertThat(merchantBalance(event.merchantId())).isEqualTo(97_640);
    }

    @Test
    void sameEventDeliveredTwiceIsPostedOnce() {
        var event = captured(newMerchant(), 100_000);

        send(event);
        send(event);   // e.g. the producer retried after a timeout

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                verify(handler, times(2)).handle(argThat(e -> e != null && e.eventId().equals(event.eventId()))));
        assertThat(entriesFor(event)).isEqualTo(1);
        assertThat(merchantBalance(event.merchantId())).isEqualTo(97_640);
    }

    @Test
    void permanentFailureGoesStraightToTheDeadLetterTopic() {
        var event = captured("m_nobody_" + UUID.randomUUID(), 1_000);   // no pricing for this merchant

        send(event);

        var deadLetter = awaitDeadLetter(event.paymentId());
        assertThat(header(deadLetter, "kafka_dlt-exception-cause-fqcn")).endsWith("UnknownMerchantException");
        assertThat(deadLetter.value()).isEqualTo(json.writeValueAsString(event));   // original text, untouched
        verify(handler, times(1)).handle(argThat(e -> e != null && e.eventId().equals(event.eventId())));   // no retries
    }

    @Test
    void malformedMessageGoesToTheDeadLetterTopicWithoutReachingTheHandler() {
        String key = "pay_broken_" + UUID.randomUUID();
        var deadLetters = meters.counter("kafka.dead.letters", "topic", Topics.PAYMENTS);
        double before = deadLetters.count();

        kafkaTemplate.send(Topics.PAYMENTS, key, "{this is not json");

        var deadLetter = awaitDeadLetter(key);
        long until = System.currentTimeMillis() + 5_000;     // counted right after the publish: allow a moment
        while (deadLetters.count() < before + 1 && System.currentTimeMillis() < until) {
            Thread.onSpinWait();
        }
        assertThat(deadLetters.count()).isEqualTo(before + 1);    // M11: the dead letter shows on the dashboard
        assertThat(deadLetter.value()).isEqualTo("{this is not json");
        assertThat(header(deadLetter, "kafka_dlt-exception-cause-fqcn")).contains("jackson");
        verify(handler, never()).handle(argThat(e -> e != null && e.paymentId().equals(key)));
    }

    @Test
    void temporaryFailureIsRetriedAndThenSucceeds() {
        var event = captured(newMerchant(), 100_000);
        doThrow(new QueryTimeoutException("database slow"))
                .doThrow(new QueryTimeoutException("database slow"))
                .doCallRealMethod()
                .when(handler).handle(argThat(e -> e != null && e.eventId().equals(event.eventId())));

        send(event);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(entriesFor(event)).isEqualTo(1));
        verify(handler, times(3)).handle(argThat(e -> e != null && e.eventId().equals(event.eventId())));
    }

    @Test
    void temporaryFailureThatNeverRecoversEndsInTheDeadLetterTopicAfterRetries() {
        var event = captured(newMerchant(), 100_000);
        doThrow(new QueryTimeoutException("database down"))
                .when(handler).handle(argThat(e -> e != null && e.eventId().equals(event.eventId())));

        send(event);

        var deadLetter = awaitDeadLetter(event.paymentId());
        assertThat(header(deadLetter, "kafka_dlt-exception-cause-fqcn")).endsWith("QueryTimeoutException");
        verify(handler, times(3)).handle(argThat(e -> e != null && e.eventId().equals(event.eventId())));
        assertThat(entriesFor(event)).isZero();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void send(PaymentEvent event) {
        kafkaTemplate.send(Topics.PAYMENTS, event.paymentId(), json.writeValueAsString(event)).join();
    }

    /** Reads the DLT with a fresh consumer group until the record with this key shows up. */
    private ConsumerRecord<String, String> awaitDeadLetter(String key) {
        Map<String, Object> props = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "dlt-reader-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (var consumer = new KafkaConsumer<String, String>(props)) {
            consumer.subscribe(List.of(Topics.PAYMENTS_DLT));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (System.nanoTime() < deadline) {
                for (var record : consumer.poll(Duration.ofMillis(500))) {
                    if (key.equals(record.key())) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("no dead letter with key " + key + " within 30s");
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        var h = record.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }

    private String newMerchant() {
        String id = "m_" + UUID.randomUUID();
        jdbc.sql("INSERT INTO merchant_pricing (merchant_id, fee_bps) VALUES (:m, 200)").param("m", id).update();
        return id;
    }

    private static PaymentCaptured captured(String merchantId, long amount) {
        return new PaymentCaptured(UUID.randomUUID(), 1, Instant.now(), "pay_" + UUID.randomUUID(), merchantId, amount, "INR");
    }

    private long entriesFor(PaymentCaptured event) {
        return jdbc.sql("SELECT count(*) FROM journal_entries WHERE reference = :r")
                .param("r", "capture:" + event.paymentId()).query(Long.class).single();
    }

    private long merchantBalance(String merchantId) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(CASE p.direction WHEN 'CREDIT' THEN p.amount ELSE -p.amount END), 0)
                        FROM postings p JOIN accounts a ON a.id = p.account_id WHERE a.code = :c""")
                .param("c", "merchant_payable:" + merchantId + ":INR").query(Long.class).single();
    }
}
