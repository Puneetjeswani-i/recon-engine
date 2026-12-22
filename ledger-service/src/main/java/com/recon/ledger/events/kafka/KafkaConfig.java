package com.recon.ledger.events.kafka;

import com.recon.common.events.Topics;
import com.recon.ledger.domain.UnbalancedEntryException;
import com.recon.ledger.events.ExceedsCapturedAmountException;
import com.recon.ledger.events.InvalidPricingException;
import com.recon.ledger.events.UnknownMerchantException;
import com.recon.ledger.events.UnsupportedEventVersionException;
import com.recon.ledger.service.AccountNotFoundException;
import com.recon.ledger.service.CurrencyMismatchException;
import java.time.Duration;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import tools.jackson.core.JacksonException;

/**
 * Kafka wiring for payment events: the topics, and what happens when handling an event fails.
 *
 * <p>Failures come in two kinds:
 * <ul>
 *   <li><b>Permanent</b>: retrying gives the same answer (unknown merchant, over-refund, bad JSON...).
 *       The event goes straight to {@link Topics#PAYMENTS_DLT} so it stops blocking its partition.</li>
 *   <li><b>Temporary</b>: anything else, e.g. the database is briefly down. Retried with growing waits,
 *       and only sent to the DLT if it still fails after {@code max-retries}.</li>
 * </ul>
 */
@Configuration
@EnableScheduling   // for the OutboxPublisher poller
@ConditionalOnProperty(name = "ledger.kafka.enabled", havingValue = "true")
public class KafkaConfig {

    static final int PARTITIONS = Topics.PARTITIONS;

    @Bean
    NewTopic paymentsTopic() {
        return TopicBuilder.name(Topics.PAYMENTS).partitions(PARTITIONS).replicas(1).build();
    }

    /** Same partition count as the main topic, so a dead letter can keep its key → partition mapping. */
    @Bean
    NewTopic paymentsDeadLetterTopic() {
        return TopicBuilder.name(Topics.PAYMENTS_DLT).partitions(PARTITIONS).replicas(1).build();
    }

    /** EntryPosted events for recon-service, from the outbox. */
    @Bean
    NewTopic ledgerEntriesTopic() {
        return TopicBuilder.name(Topics.LEDGER_ENTRIES).partitions(PARTITIONS).replicas(1).build();
    }

    /** Spring Boot plugs this into the default listener container factory. */
    @Bean
    DefaultErrorHandler paymentErrorHandler(
            KafkaTemplate<?, ?> template,
            io.micrometer.core.instrument.MeterRegistry meters,
            @Value("${ledger.kafka.retry.initial-interval}") Duration initialInterval,
            @Value("${ledger.kafka.retry.max-interval}") Duration maxInterval,
            @Value("${ledger.kafka.retry.max-retries}") int maxRetries) {

        // The dead letter keeps the original key and raw text; Spring adds headers saying why it failed.
        var toDeadLetterTopic = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(Topics.PAYMENTS_DLT, record.partition()));

        var backOff = new ExponentialBackOffWithMaxRetries(maxRetries);
        backOff.setInitialInterval(initialInterval.toMillis());
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(maxInterval.toMillis());

        // M11: count every dead letter, so "messages we gave up on" is a graph and can raise an alert
        var deadLetters = io.micrometer.core.instrument.Counter.builder("kafka.dead.letters")
                .tag("topic", Topics.PAYMENTS).description("messages sent to the dead-letter topic").register(meters);
        var handler = new DefaultErrorHandler((record, ex) -> {
            toDeadLetterTopic.accept(record, ex);
            deadLetters.increment();
        }, backOff);
        handler.addNotRetryableExceptions(
                JacksonException.class,                  // not valid JSON / not a valid event
                IllegalArgumentException.class,          // event failed its own checks
                UnsupportedEventVersionException.class,
                UnknownMerchantException.class,
                InvalidPricingException.class,
                ExceedsCapturedAmountException.class,
                CurrencyMismatchException.class,
                AccountNotFoundException.class,
                UnbalancedEntryException.class,
                ArithmeticException.class);
        return handler;
    }
}
