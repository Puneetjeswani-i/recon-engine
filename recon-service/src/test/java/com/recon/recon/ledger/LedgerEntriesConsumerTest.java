package com.recon.recon.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.recon.common.events.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** The ledger's outbox events, through real Kafka, end up in recon's ledger_txns. */
@SpringBootTest(properties = "recon.kafka.enabled=true")
@Testcontainers
class LedgerEntriesConsumerTest {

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

    @Test
    void entryPostedEventsBecomeLedgerTxnsOnce() {
        String pay = "pay_" + UUID.randomUUID();
        var event = LedgerEntryHandlerTest.capture(pay, 250_000, Instant.now());
        String json = JsonMapper.builder().build().writeValueAsString(event);

        kafkaTemplate.send(Topics.LEDGER_ENTRIES, pay, json);
        kafkaTemplate.send(Topics.LEDGER_ENTRIES, pay, json);   // the outbox may send twice

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(jdbc.sql("SELECT count(*) FROM ledger_txns WHERE payment_id = :p").param("p", pay)
                        .query(Long.class).single()).isEqualTo(1));
    }
}
