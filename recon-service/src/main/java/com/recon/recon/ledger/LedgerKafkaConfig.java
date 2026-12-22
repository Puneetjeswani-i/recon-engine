package com.recon.recon.ledger;

import com.recon.common.events.Topics;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;

/**
 * Failures: unreadable events go straight to ledger.entries.DLT; anything else (the DB is down) is retried
 * with backoff up to ~1 minute, then dead-lettered. Same idea as the ledger's own consumer (M4).
 */
@Configuration
@ConditionalOnProperty(name = "recon.kafka.enabled", havingValue = "true")
class LedgerKafkaConfig {

    static final String DLT = Topics.LEDGER_ENTRIES + ".DLT";

    @Bean
    NewTopic ledgerEntriesTopic() {   // the ledger creates it too; same name + partitions = no-op
        return TopicBuilder.name(Topics.LEDGER_ENTRIES).partitions(Topics.PARTITIONS).replicas(1).build();
    }

    @Bean
    NewTopic ledgerEntriesDeadLetterTopic() {
        return TopicBuilder.name(DLT).partitions(Topics.PARTITIONS).replicas(1).build();
    }

    @Bean
    DefaultErrorHandler ledgerEntriesErrorHandler(KafkaTemplate<?, ?> template,
                                                  io.micrometer.core.instrument.MeterRegistry meters) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(DLT, record.partition()));
        var backOff = new ExponentialBackOff(1_000, 2.0);
        backOff.setMaxElapsedTime(60_000);
        // M11: count every dead letter, so "messages we gave up on" is a graph and can raise an alert
        var deadLetters = io.micrometer.core.instrument.Counter.builder("kafka.dead.letters")
                .tag("topic", Topics.LEDGER_ENTRIES).description("messages sent to the dead-letter topic").register(meters);
        var handler = new DefaultErrorHandler((record, ex) -> {
            recoverer.accept(record, ex);
            deadLetters.increment();
        }, backOff);
        handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class);
        return handler;
    }
}
