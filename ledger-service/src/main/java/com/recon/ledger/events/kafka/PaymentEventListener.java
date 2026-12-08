package com.recon.ledger.events.kafka;

import com.recon.common.events.PaymentEvent;
import com.recon.common.events.Topics;
import com.recon.ledger.events.PaymentEventHandler;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads payment events from Kafka and hands them to {@link PaymentEventHandler}.
 *
 * <p>The value is read as a plain String and parsed here, so a malformed message is an ordinary
 * (permanent) failure: it lands in the DLT with its original text intact for a human to inspect.
 *
 * <p>Delivery is at-least-once: the offset is committed only after {@code handle()} returns. A crash in
 * between means the event comes again, and the handler's processed_events check makes that harmless.
 */
@Component
@ConditionalOnProperty(name = "ledger.kafka.enabled", havingValue = "true")
public class PaymentEventListener {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventListener.class);

    /**
     * Not the app's mapper: the REST API rejects unknown fields (typos), but events must IGNORE them,
     * so a newer producer can add a field without breaking this consumer.
     */
    private final JsonMapper json = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private final PaymentEventHandler handler;

    public PaymentEventListener(PaymentEventHandler handler) {
        this.handler = handler;
    }

    @KafkaListener(topics = Topics.PAYMENTS)
    public void on(ConsumerRecord<String, String> record) {
        PaymentEvent event = json.readValue(record.value(), PaymentEvent.class);
        var outcome = handler.handle(event);
        if (outcome.duplicate()) {
            log.info("{} {} for {} already processed, skipped", event.getClass().getSimpleName(), event.eventId(), event.paymentId());
        } else {
            log.info("{} {} for {} posted as entry {}", event.getClass().getSimpleName(), event.eventId(), event.paymentId(), outcome.entryId());
        }
    }
}
