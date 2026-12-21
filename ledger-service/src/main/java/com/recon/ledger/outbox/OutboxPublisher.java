package com.recon.ledger.outbox;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sends outbox rows to Kafka, then marks them sent.
 *
 * <p>Order of operations, and what a crash at each point means:
 * <ol>
 *   <li>lock a batch of unsent rows (other pollers skip them);</li>
 *   <li>send them and WAIT until Kafka has stored every one: a crash here → nothing marked, all resent later;</li>
 *   <li>mark them sent and commit: a crash right before the commit → already in Kafka, sent AGAIN later.</li>
 * </ol>
 * So delivery is at-least-once, and consumers dedupe on eventId. It is never at-most-once: a row is only
 * marked after Kafka confirmed it.
 *
 * <p>Ordering: one poller sends a batch in id order, so messages with the same key stay in order. With two
 * ledger instances, each takes different rows and they may interleave; per-key order then relies on the
 * consumer (recon) tolerating it. Fine for now, revisit if recon needs strict order.
 */
@Component
@ConditionalOnProperty(name = "ledger.kafka.enabled", havingValue = "true")
public class OutboxPublisher {

    static final int BATCH = 100;

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;

    public OutboxPublisher(OutboxRepository outbox, KafkaTemplate<String, String> kafka) {
        this.outbox = outbox;
        this.kafka = kafka;
    }

    /** @return how many messages were sent */
    @Scheduled(fixedDelayString = "${ledger.outbox.poll-interval}")
    @Transactional
    public int publishBatch() throws Exception {
        List<OutboxMessage> batch = outbox.claimUnsent(BATCH);
        if (batch.isEmpty()) {
            return 0;
        }
        CompletableFuture<?>[] acks = batch.stream()
                .map(this::send)
                .toArray(CompletableFuture[]::new);
        CompletableFuture.allOf(acks).get(30, TimeUnit.SECONDS);   // any failure → exception → rollback → retried
        outbox.markSent(batch.stream().map(OutboxMessage::id).toList());
        return batch.size();
    }

    /** send inside the trace that wrote the row, so the Kafka message (and recon) continue that trace */
    private CompletableFuture<?> send(OutboxMessage m) {
        try (var ignored = TraceCarrier.resume(m.traceparent())) {
            return kafka.send(m.topic(), m.key(), m.payload());
        }
    }
}
